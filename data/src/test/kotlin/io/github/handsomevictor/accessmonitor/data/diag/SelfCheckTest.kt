package io.github.handsomevictor.accessmonitor.data.diag

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.json.Json
import io.github.handsomevictor.accessmonitor.core.json.JsonValue
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.model.UsageDay
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.DAY
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.HOUR
import io.github.handsomevictor.accessmonitor.data.db.MonitorDatabase
import io.github.handsomevictor.accessmonitor.data.gateway.FakeAppOpsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeGrantGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeNetStatsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakePackageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeSpecialAccessGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeUsageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.data.job.SnapshotSchedule
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshPipeline
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshTrigger
import io.github.handsomevictor.accessmonitor.data.refresh.Sources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SelfCheckTest {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var db: MonitorDatabase
    private val packages = FakePackageGateway()
    private val special = FakeSpecialAccessGateway()
    private val appOps = FakeAppOpsGateway()
    private val net = FakeNetStatsGateway()
    private val usage = FakeUsageGateway()
    private val grants = FakeGrantGateway()
    private val now = 100 * DAY + 10 * HOUR
    private var nanos = 0L

    @Before
    fun open() {
        db = Room.inMemoryDatabaseBuilder(context, MonitorDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun close() {
        db.close()
    }

    /** 假的计时器: 每问一次走 5 毫秒，所以每个数据源"花了" 5 毫秒。 */
    private fun check() = SelfCheck(
        packages, special, appOps, net, usage, grants, db,
        job = { SnapshotSchedule.status(context) },
        sdk = 37,
        clock = { now },
        nanoTime = { nanos.also { nanos += 5_000_000 } },
    )

    private fun app(name: String, uid: Int, system: Boolean, signers: Set<String>, installer: String?) = AppState(
        AppRecord(name, uid, "Secret label", 1, "1", isSystem = system, hasLauncher = !system, installer = installer, signingSha256 = signers, targetSdk = 35, firstInstall = 1, lastUpdate = 1),
        mapOf("android.permission.CAMERA" to PermissionState(true, Protection.DANGEROUS)),
    )

    private fun fillEverything() {
        packages.result = Reading.Ok(listOf(app("com.example.a", 10_001, false, setOf("aa11"), "com.example.store"), app("com.example.b", 1_000, true, emptySet(), null)))
        special.result = mapOf(SpecialAccessType.ACCESSIBILITY to Reading.Ok(setOf("com.example.a", "com.example.b")))
        appOps.result = Reading.Ok(
            mapOf(
                "com.example.a" to mapOf(
                    OpCatalog.CAMERA to OpAccess(OpMode.ALLOWED, lastAccessBackground = now - HOUR, running = true),
                    OpCatalog.RECORD_AUDIO to OpAccess(OpMode.IGNORED, lastReject = now - HOUR),
                ),
            ),
        )
        net.result = Reading.Ok(listOf(NetUsage(10_001, now - 3 * HOUR, now - HOUR, NetworkType.WIFI, rxForeground = 100, txBackground = 23), NetUsage(1_000, now - 3 * HOUR, now - HOUR, NetworkType.MOBILE, rxBackground = 7)))
        usage.result = Reading.Ok(
            listOf(
                UsageDay("com.example.a", now - 34 * HOUR, now - 10 * HOUR, foregroundMs = 5, lastUsed = now - 20 * HOUR),
                UsageDay("com.example.a", now - 10 * HOUR, now - HOUR, foregroundMs = 5, lastUsed = null),
                UsageDay("com.example.b", now - 10 * HOUR, now - 9 * HOUR - 30 * 60_000, foregroundMs = 0, lastUsed = null),
            ),
        )
        grants.grants = Grants(appOpsStats = true, usageAccess = true, notifications = false)
    }

    @Test
    fun `每个数据源都有一项 - 读到了的有数量和耗时`() {
        fillEverything()
        val report = check().run()
        assertEquals(now to 37, report.time to report.sdk)
        assertEquals(Grants(appOpsStats = true, usageAccess = true, notifications = false), report.grants)
        assertEquals(
            listOf(Sources.PACKAGES) + SpecialAccessType.entries.map(Sources::special) + listOf(Sources.APP_OPS, Sources.NET, Sources.USAGE),
            report.items.map { it.source },
        )
        assertTrue(report.items.all { it.ok })
        val items = report.items.associateBy { it.source }
        assertEquals(
            mapOf("apps" to 2L, "system" to 1L, "withLauncher" to 1L, "withSigners" to 1L, "withInstaller" to 1L, "permissions" to 2L),
            items.getValue(Sources.PACKAGES).numbers,
        )
        assertEquals(5L, items.getValue(Sources.PACKAGES).millis)
        assertEquals(mapOf("holders" to 2L), items.getValue(Sources.special(SpecialAccessType.ACCESSIBILITY)).numbers)
        assertEquals(mapOf("holders" to 0L), items.getValue(Sources.special(SpecialAccessType.DEFAULT_SMS)).numbers)
        assertEquals("特殊权限是一次调用，耗时记在第一种上", listOf(5L, 0L), SpecialAccessType.entries.take(2).map { items.getValue(Sources.special(it)).millis })
        assertEquals(
            mapOf("packages" to 1L, "entries" to 2L, "withAccess" to 1L, "withBackgroundAccess" to 1L, "withReject" to 1L, "running" to 1L),
            items.getValue(Sources.APP_OPS).numbers,
        )
        assertEquals(mapOf("rows" to 2L, "uids" to 2L, "bytes" to 130L), items.getValue(Sources.NET).numbers)
        assertEquals(
            mapOf(
                "rows" to 3L, "packages" to 2L, "withLastUsed" to 1L, "distinctStarts" to 2L,
                "oldestStartHoursAgo" to 34L, "newestStartHoursAgo" to 10L, "longestSpanHours" to 24L, "shortestSpanMinutes" to 30L,
            ),
            items.getValue(Sources.USAGE).numbers,
        )
        assertEquals("特殊权限拿到的是刚读到的 App 列表", listOf("com.example.a", "com.example.b"), special.lastApps)
        assertEquals("流量问最近 7 天", listOf((now - 7 * DAY) until now), net.queries)
        assertEquals("使用情况问最近 10 天", listOf((now - 10 * DAY) until now), usage.queries)
    }

    @Test
    fun `读不到的带原因，没有数量；网关抛异常也只是那一项读不到`() {
        packages.result = Reading.Unavailable(Reading.Reason.FAILED, "boom")
        special.result = mapOf(SpecialAccessType.DEFAULT_DIALER to Reading.Unavailable(Reading.Reason.UNSUPPORTED))
        appOps.result = Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        net.failure = IllegalStateException("x")
        usage.result = Reading.Ok(emptyList())
        val items = check().run().items.associateBy { it.source }
        assertEquals(Reading.Unavailable(Reading.Reason.FAILED, "boom"), items.getValue(Sources.PACKAGES).unavailable)
        assertEquals(emptyMap<String, Long>(), items.getValue(Sources.PACKAGES).numbers)
        assertEquals(Reading.Reason.UNSUPPORTED, items.getValue(Sources.special(SpecialAccessType.DEFAULT_DIALER)).unavailable!!.reason)
        assertEquals(true, items.getValue(Sources.special(SpecialAccessType.OVERLAY)).ok)
        assertEquals(Reading.Unavailable(Reading.Reason.NOT_GRANTED), items.getValue(Sources.APP_OPS).unavailable)
        assertEquals(Reading.Unavailable(Reading.Reason.FAILED, "IllegalStateException"), items.getValue(Sources.NET).unavailable)
        assertEquals("读到了但是空的: 数量是 0，不是读不到", 0L, items.getValue(Sources.USAGE).numbers.getValue("rows"))
        assertEquals(-1L, items.getValue(Sources.USAGE).numbers.getValue("oldestStartHoursAgo"))

        special.failure = IllegalStateException("x")
        val failed = check().run().items.filter { it.source.startsWith("special:") }
        assertEquals(SpecialAccessType.entries.size, failed.size)
        assertTrue(failed.all { it.unavailable == Reading.Unavailable(Reading.Reason.FAILED, "IllegalStateException") })
    }

    @Test
    fun `定时任务和数据库的情况；诊断不改数据库`() = runBlocking {
        fillEverything()
        val empty = check().run()
        assertNull(empty.job)
        assertEquals(StoreStatus(apps = 0, snapshots = 0, lastSnapshotTime = null, lastSnapshotTrigger = null, findings = 0), empty.store)

        check(SnapshotSchedule.ensureScheduled(context))
        val pipeline = RefreshPipeline(db, packages, special, appOps, net, usage, clock = { now }, dispatcher = Dispatchers.Unconfined)
        check(pipeline.refresh(RefreshTrigger.SCHEDULED).toString().isNotEmpty())
        val report = check().run()
        assertEquals(JobStatus(periodMs = 6 * HOUR, requiresIdle = true, requiresBatteryNotLow = true, requiresCharging = false, persisted = true), report.job)
        assertEquals(2 to 1, report.store.apps to report.store.snapshots)
        assertEquals(now to "scheduled", report.store.lastSnapshotTime to report.store.lastSnapshotTrigger)
        assertNull("没告诉它刷新用了多久时是空的", report.store.lastRefreshMs)
        val timed = SelfCheck(packages, special, appOps, net, usage, grants, db, job = { null }, sdk = 37, clock = { now }, lastRefreshMs = { pipeline.lastDurationMs })
        assertEquals(pipeline.lastDurationMs, timed.run().store.lastRefreshMs)
        check(pipeline.lastDurationMs != null)
        assertTrue("刷新用了多久写进 JSON", SelfCheck.toJson(timed.run()).contains("\"lastRefreshMs\":${pipeline.lastDurationMs}"))
        assertTrue(report.store.findings > 0)
        assertEquals("诊断本身不写数据库", 1, db.feedDao().snapshotCount())
    }

    @Test
    fun `JSON - 字段齐全，能被解析，里面没有包名和 App 名称`() {
        fillEverything()
        check(SnapshotSchedule.ensureScheduled(context))
        val text = SelfCheck.toJson(check().run())
        assertTrue("没有包名", !text.contains("com.example"))
        assertTrue("没有 App 名称", !text.contains("Secret"))
        val root = Json.parse(text) as JsonValue.Obj
        assertEquals(listOf("time", "sdk", "grants", "items", "job", "store"), root.fields.keys.toList())
        assertEquals(JsonValue.Num(37), root.fields["sdk"])
        val items = (root.fields.getValue("items") as JsonValue.Arr).items.map { it as JsonValue.Obj }
        assertEquals(4 + SpecialAccessType.entries.size, items.size)
        val first = items.first().fields
        assertEquals(listOf("source", "ok", "reason", "detail", "millis", "numbers"), first.keys.toList())
        assertEquals(JsonValue.Str("packages") to JsonValue.Bool(true), first["source"] to first["ok"])
        assertEquals(JsonValue.Null, first["reason"])
        assertEquals(JsonValue.Num(2), (first.getValue("numbers") as JsonValue.Obj).fields["apps"])
        assertEquals(JsonValue.Num(6 * HOUR), (root.fields.getValue("job") as JsonValue.Obj).fields["periodMs"])
        assertEquals(JsonValue.Null, (root.fields.getValue("store") as JsonValue.Obj).fields["lastSnapshotTrigger"])
        assertEquals(JsonValue.Bool(true), (root.fields.getValue("grants") as JsonValue.Obj).fields["usageAccess"])

        // 读不到的项: 原因写进 JSON；任务没登记时 job 是 null。
        appOps.result = Reading.Unavailable(Reading.Reason.NOT_GRANTED, "x")
        context.getSystemService(android.app.job.JobScheduler::class.java).cancelAll()
        val failed = Json.parse(SelfCheck.toJson(check().run())) as JsonValue.Obj
        val ops = (failed.fields.getValue("items") as JsonValue.Arr).items.map { it as JsonValue.Obj }.single { it.fields["source"] == JsonValue.Str("appops") }
        assertEquals(listOf<JsonValue?>(JsonValue.Bool(false), JsonValue.Str("NOT_GRANTED"), JsonValue.Str("x")), listOf(ops.fields["ok"], ops.fields["reason"], ops.fields["detail"]))
        assertEquals(JsonValue.Null, failed.fields["job"])
    }
}
