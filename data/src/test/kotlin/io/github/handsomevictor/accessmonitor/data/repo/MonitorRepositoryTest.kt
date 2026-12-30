package io.github.handsomevictor.accessmonitor.data.repo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.catalog.PackageCatalog
import io.github.handsomevictor.accessmonitor.core.json.ChangeEventCodec
import io.github.handsomevictor.accessmonitor.core.model.AppComponents
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.model.UsageDay
import io.github.handsomevictor.accessmonitor.core.overview.UidTraffic
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.DAY
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.HOUR
import io.github.handsomevictor.accessmonitor.data.db.ChangeEventEntity
import io.github.handsomevictor.accessmonitor.data.db.FindingEntity
import io.github.handsomevictor.accessmonitor.data.db.MonitorDatabase
import io.github.handsomevictor.accessmonitor.data.db.TrustEntity
import io.github.handsomevictor.accessmonitor.data.gateway.FakeAppOpsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeComponentGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeNetStatsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakePackageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeSpecialAccessGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeUsageGateway
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshOutcome
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshPipeline
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshTrigger
import io.github.handsomevictor.accessmonitor.data.refresh.Sources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 仓库: 刷新后界面能从 Flow 拿到什么。用假网关和内存里的数据库测。 */
@RunWith(AndroidJUnit4::class)
class MonitorRepositoryTest {

    private lateinit var db: MonitorDatabase
    private lateinit var repository: MonitorRepository
    private val packages = FakePackageGateway()
    private val special = FakeSpecialAccessGateway()
    private val appOps = FakeAppOpsGateway()
    private val net = FakeNetStatsGateway()
    private val usage = FakeUsageGateway()
    private val components = FakeComponentGateway()
    private val day0 = 100 * DAY
    private var now = day0 + 10 * HOUR
    private val camera = "android.permission.CAMERA"
    private val a = "com.example.a"
    private val b = "com.example.b"

    @Before
    fun open() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MonitorDatabase::class.java).allowMainThreadQueries().build()
        val pipeline = RefreshPipeline(db, packages, special, appOps, net, usage, clock = { now }, dispatcher = Dispatchers.Unconfined)
        repository = MonitorRepository(db, pipeline, components, clock = { now }, dispatcher = Dispatchers.Unconfined)
    }

    @After
    fun close() {
        db.close()
    }

    private fun app(name: String, uid: Int, permissions: Map<String, Boolean> = emptyMap(), installer: String? = PackageCatalog.STORE_INSTALLERS.first()) = AppState(
        AppRecord(name, uid, "Label $name", 1, "1", isSystem = false, hasLauncher = true, installer = installer, signingSha256 = setOf("aa11"), targetSdk = 35, firstInstall = 1, lastUpdate = 1),
        permissions.mapValues { PermissionState(it.value, Protection.DANGEROUS) },
    )

    private fun refresh() = runBlocking { check(repository.refresh(RefreshTrigger.MANUAL) is RefreshOutcome.Done) }

    @Test
    fun `还没刷新过时 - 全部是空的，不是报错`() = runBlocking {
        assertEquals(emptyList<InstalledApp>(), repository.apps.first())
        assertNull(repository.app(a).first())
        assertEquals(emptyMap<String, SourceStatus>(), repository.sources.first())
        assertNull(repository.lastRefresh.first())
        assertEquals(emptyList<FeedItem>(), repository.feed(10).first())
        assertEquals(emptyList<StoredFinding>(), repository.findings.first())
    }

    @Test
    fun `刷新后 - App 列表、详情、访问记录、流量、使用情况都能读到`() = runBlocking {
        packages.result = Reading.Ok(listOf(app(a, 10_001, mapOf(camera to false)), app(b, 10_002)))
        special.result = mapOf(SpecialAccessType.ACCESSIBILITY to Reading.Ok(setOf(a)))
        appOps.result = Reading.Ok(mapOf(a to mapOf(OpCatalog.CAMERA to OpAccess(OpMode.IGNORED, lastAccessBackground = now - HOUR, lastReject = now - 2 * HOUR))))
        net.result = Reading.Ok(listOf(NetUsage(10_001, day0 + 2 * HOUR, day0 + 4 * HOUR, NetworkType.WIFI, txBackground = 500)))
        usage.result = Reading.Ok(listOf(UsageDay(a, day0, day0 + 9 * HOUR, foregroundMs = 60_000, lastUsed = day0 + 9 * HOUR)))
        refresh()

        assertEquals(listOf(a to setOf(SpecialAccessType.ACCESSIBILITY), b to emptySet()), repository.apps.first().map { it.app.packageName to it.specialAccess })
        assertEquals(now, repository.lastRefresh.first())
        val detail = repository.app(a).first()!!
        assertEquals("Label $a", detail.app.label)
        assertEquals(mapOf(camera to PermissionState(false, Protection.DANGEROUS)), detail.permissions)
        assertEquals(setOf(SpecialAccessType.ACCESSIBILITY), detail.specialAccess)
        assertEquals("别的 App 的特殊权限不算到它头上", emptySet<SpecialAccessType>(), repository.app(b).first()!!.specialAccess)
        assertEquals(mapOf(camera to now), detail.deniedSince)
        assertEquals(now to null, detail.firstSeen to detail.removedAt)
        assertEquals(OpAccess(OpMode.IGNORED, lastAccessBackground = now - HOUR, lastReject = now - 2 * HOUR), repository.ops(a).first()[OpCatalog.CAMERA])
        assertEquals(listOf(now - HOUR), repository.timeline(a, 0).first().map { it.time })
        assertEquals(listOf(NetUsage(10_001, day0, day0 + DAY, NetworkType.WIFI, txBackground = 500)), repository.traffic(10_001, 0).first())
        assertEquals(listOf(60_000L), repository.usage(a, 0).first().map { it.foregroundMs })
        assertEquals(emptyList<Long>(), repository.usage(a, day0 + 9 * HOUR).first().map { it.foregroundMs })
    }

    @Test
    fun `应用列表的一行 - 权限类别、最近访问、7 天后台流量、提示概况`() = runBlocking {
        val location = "android.permission.ACCESS_FINE_LOCATION"
        packages.result = Reading.Ok(
            listOf(
                app(a, 10_001, mapOf(camera to true, location to false, "android.permission.INTERNET" to true)),
                app(b, 10_002, mapOf(location to true)),
                app("com.example.c", 10_002),
            ),
        )
        special.result = mapOf(SpecialAccessType.USAGE_ACCESS to Reading.Ok(setOf(b)))
        appOps.result = Reading.Ok(mapOf(a to mapOf(OpCatalog.CAMERA to OpAccess(OpMode.ALLOWED, lastAccessForeground = now - HOUR))))
        net.result = Reading.Ok(
            listOf(
                // 窗口里的两天（含今天）要加起来；窗口以前的不算；前台的不算。
                NetUsage(10_001, day0, day0 + DAY, NetworkType.WIFI, rxBackground = 300, txBackground = 200, rxForeground = 9_000),
                NetUsage(10_001, day0 - 6 * DAY, day0 - 5 * DAY, NetworkType.MOBILE, txBackground = 50),
                NetUsage(10_001, day0 - 7 * DAY, day0 - 6 * DAY, NetworkType.WIFI, txBackground = 70_000),
                NetUsage(10_002, day0, day0 + DAY, NetworkType.WIFI, rxBackground = 8),
            ),
        )
        refresh()

        val rows = repository.appList().first().associateBy { it.packageName }
        assertEquals(listOf(a, b, "com.example.c"), rows.keys.toList())
        val rowA = rows.getValue(a)
        assertEquals("Label $a", rowA.label)
        assertEquals("没授予的位置权限和不归类的联网权限都不算", setOf(DataCategory.CAMERA), rowA.granted)
        assertEquals(mapOf(DataCategory.CAMERA to now - HOUR), rowA.lastAccess)
        assertEquals(550L, rowA.backgroundBytes)
        assertEquals(false, rowA.sharedUid)
        val rowB = rows.getValue(b)
        assertEquals(setOf(DataCategory.LOCATION, DataCategory.USAGE_STATS), rowB.granted)
        assertEquals(8L to true, rowB.backgroundBytes to rowB.sharedUid)
        assertEquals("共用一个 UID 的 App 流量一样（分不开）", 8L to true, rows.getValue("com.example.c").let { it.backgroundBytes to it.sharedUid })
        assertEquals(MonitorRepository.trafficWindowStart(now), day0 - 6 * DAY)

        // 提示概况跟着数据库里的提示走；标了信任的不算。
        val stored = repository.findings.first()
        val summary = stored.filter { it.finding.packageName == b }
        assertEquals(summary.size, rows.getValue(b).findings.count)
        if (summary.isNotEmpty()) {
            for (item in summary) repository.setTrusted(b, item.finding.rule, true)
            assertEquals(0, repository.appList().first().first { it.packageName == b }.findings.count)
        }
    }

    @Test
    fun `每个 UID 的流量 - 后台和全部分开合计，只算起点那天以后的；存档从哪天开始`() = runBlocking {
        assertEquals(emptyList<UidTraffic>(), repository.trafficByUid(0).first())
        assertNull(repository.trafficRecordedSince.first())
        packages.result = Reading.Ok(listOf(app(a, 10_001), app(b, 10_002)))
        net.result = Reading.Ok(
            listOf(
                NetUsage(10_001, day0, day0 + DAY, NetworkType.WIFI, rxBackground = 300, txBackground = 200, rxForeground = 9_000, txForeground = 500),
                NetUsage(10_001, day0, day0 + DAY, NetworkType.MOBILE, txBackground = 40),
                NetUsage(10_001, day0 - DAY, day0, NetworkType.WIFI, txBackground = 7, rxForeground = 3),
                NetUsage(10_001, day0 - 3 * DAY, day0 - 2 * DAY, NetworkType.WIFI, txBackground = 70_000),
                NetUsage(10_002, day0, day0 + DAY, NetworkType.WIFI, rxForeground = 8),
            ),
        )
        refresh()
        assertEquals(
            listOf(UidTraffic(10_001, background = 540, total = 10_040), UidTraffic(10_002, background = 0, total = 8)),
            repository.trafficByUid(day0).first(),
        )
        assertEquals(
            listOf(UidTraffic(10_001, background = 547, total = 10_050), UidTraffic(10_002, background = 0, total = 8)),
            repository.trafficByUid(day0 - DAY).first(),
        )
        assertEquals(emptyList<UidTraffic>(), repository.trafficByUid(day0 + DAY).first())
        assertEquals(day0 - 3 * DAY, repository.trafficRecordedSince.first())
    }

    @Test
    fun `还没读到流量时 - 后台流量是空的，不是 0`() = runBlocking {
        packages.result = Reading.Ok(listOf(app(a, 10_001)))
        net.result = Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        refresh()
        assertNull(repository.appList().first().single().backgroundBytes)
        assertEquals(Reading.Reason.NOT_GRANTED, repository.sources.first().getValue(Sources.NET).unavailable?.reason)
    }

    @Test
    fun `进入前台 - 距上次刷新不到 15 分钟不刷新，过了才刷新`() = runBlocking {
        packages.result = Reading.Ok(listOf(app(a, 10_001)))
        assertTrue("从来没刷新过: 要刷新", repository.refreshIfStale() is RefreshOutcome.Done)
        val first = now
        now += 14 * 60_000L
        assertNull(repository.refreshIfStale())
        assertEquals(first, repository.lastRefresh.first())
        now += 60_000L
        assertTrue(repository.refreshIfStale() is RefreshOutcome.Done)
        assertEquals(now, repository.lastRefresh.first())
        now -= HOUR
        assertTrue("上次刷新的时间在将来（改过系统时间）: 要刷新", repository.refreshIfStale() is RefreshOutcome.Done)
    }

    @Test
    fun `一个 App 声明的组件 - 现读，读不到带原因，网关抛异常也不往外抛`() = runBlocking {
        components.result = Reading.Ok(AppComponents(listOf("com.example.a.SyncService"), listOf("com.example.a.BootReceiver")))
        assertEquals(Reading.Ok(AppComponents(listOf("com.example.a.SyncService"), listOf("com.example.a.BootReceiver"))), repository.components(a))
        assertEquals(listOf(a), components.asked)
        components.result = Reading.Unavailable(Reading.Reason.FAILED, "NameNotFoundException")
        assertEquals(Reading.Unavailable(Reading.Reason.FAILED, "NameNotFoundException"), repository.components(b))
        components.failure = IllegalStateException("boom")
        assertEquals(Reading.Unavailable(Reading.Reason.FAILED, "IllegalStateException"), repository.components(a))
    }

    @Test
    fun `卸载的 App - 不在列表里，但详情还查得到并带着卸载时间`() = runBlocking {
        packages.result = Reading.Ok(listOf(app(a, 10_001, mapOf(camera to true)), app(b, 10_002)))
        refresh()
        now += HOUR
        packages.result = Reading.Ok(listOf(app(b, 10_002)))
        refresh()
        assertEquals(listOf(b), repository.apps.first().map { it.app.packageName })
        val detail = repository.app(a).first()!!
        assertEquals(now, detail.removedAt)
        assertEquals(emptyMap<String, PermissionState>(), detail.permissions)
        assertEquals(listOf("Removed"), repository.feedOf(a, 10).first().map { it.event::class.simpleName })
    }

    @Test
    fun `读不到的数据源带着原因；读到了的没有原因`() = runBlocking {
        packages.result = Reading.Ok(listOf(app(a, 10_001)))
        appOps.result = Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        usage.result = Reading.Unavailable(Reading.Reason.UNSUPPORTED, "UnsupportedOperationException")
        refresh()
        val sources = repository.sources.first()
        assertEquals(4 + SpecialAccessType.entries.size, sources.size)
        val ok = sources.getValue(Sources.PACKAGES)
        assertEquals(SourceStatus(Sources.PACKAGES, lastAttempt = now, lastOk = now, okSince = now, unavailable = null), ok)
        assertEquals(Reading.Unavailable(Reading.Reason.NOT_GRANTED), sources.getValue(Sources.APP_OPS).unavailable)
        assertNull(sources.getValue(Sources.APP_OPS).lastOk)
        assertEquals(Reading.Unavailable(Reading.Reason.UNSUPPORTED, "UnsupportedOperationException"), sources.getValue(Sources.USAGE).unavailable)
        assertNull(sources.getValue(Sources.special(SpecialAccessType.DEFAULT_SMS)).unavailable)
    }

    @Test
    fun `动态 - 新的在前，数量有上限，读不懂的记录跳过`() = runBlocking {
        packages.result = Reading.Ok(listOf(app(a, 10_001)))
        refresh()
        now += HOUR
        packages.result = Reading.Ok(listOf(app(a, 10_001), app(b, 10_002)))
        refresh()
        now += HOUR
        packages.result = Reading.Ok(listOf(app(b, 10_002)))
        refresh()
        db.feedDao().insertChanges(listOf(ChangeEventEntity(snapshotId = 1, time = now + 1, packageName = a, type = "future", detailJson = "{broken")))

        val feed = repository.feed(10).first()
        assertEquals(listOf("Removed:$a", "Installed:$b"), feed.map { "${it.event::class.simpleName}:${it.event.packageName}" })
        assertEquals(listOf(now, now - HOUR), feed.map { it.time })
        assertTrue(feed.first().event is ChangeEvent.Removed)
        assertEquals(1, repository.feed(2).first().size)
    }

    @Test
    fun `一个 App 的提示 - 只有它自己的，别的 App 的不混进来`() = runBlocking {
        // 两个都不是从应用商店装的: 各命中一条 R17。
        packages.result = Reading.Ok(listOf(app(a, 10_001, installer = null), app(b, 10_002, installer = null)))
        refresh()
        assertEquals(2, repository.findings.first().size)
        assertEquals(listOf(a to RuleId.R17), repository.findingsOf(a).first().map { it.finding.packageName to it.finding.rule })
        repository.setTrusted(b, RuleId.R17, trusted = true)
        assertEquals(listOf(false), repository.findingsOf(a).first().map { it.trusted })
        assertEquals(listOf(true), repository.findingsOf(b).first().map { it.trusted })
        assertEquals(emptyList<StoredFinding>(), repository.findingsOf("com.example.none").first())
    }

    @Test
    fun `信任列表 - 带着 App 的名称，按名称排序；取消以后就没了；记录没了的只剩包名；不认识的规则跳过`() = runBlocking {
        assertEquals(emptyList<TrustedRule>(), repository.trusts.first())
        // 名称和包名的顺序故意相反: 排序看的是名称。
        packages.result = Reading.Ok(
            listOf(
                app(a, 10_001).let { it.copy(app = it.app.copy(label = "Zebra")) },
                app(b, 10_002).let { it.copy(app = it.app.copy(label = "apple")) },
            ),
        )
        refresh()
        repository.setTrusted(a, RuleId.R17, trusted = true)
        now += HOUR
        repository.setTrusted(b, RuleId.R17, trusted = true)
        repository.setTrusted(b, RuleId.R01, trusted = true)
        // 一个本 App 没有记录的包（比如卸载很久、记录已经清掉），和一条这个版本不认识的规则。
        db.feedDao().insertTrust(TrustEntity("com.example.gone", "R02", 5))
        db.feedDao().insertTrust(TrustEntity(a, "R99", 6))

        val trusts = repository.trusts.first()
        assertEquals(
            listOf(Triple(b, RuleId.R01, "apple"), Triple(b, RuleId.R17, "apple"), Triple("com.example.gone", RuleId.R02, null), Triple(a, RuleId.R17, "Zebra")),
            trusts.map { Triple(it.packageName, it.rule, it.app?.label) },
        )
        assertEquals("标记的时间", listOf(now, now, 5L, now - HOUR), trusts.map { it.since })
        // 还装着的: 不是已卸载，详情页打得开。没有记录、变化记录里也找不到的: 算已卸载，详情页打不开。
        assertEquals(listOf(false, false, true, false), trusts.map { it.removed })
        assertEquals(listOf(true, true, false, true), trusts.map { it.recorded })

        repository.setTrusted(b, RuleId.R17, trusted = false)
        repository.setTrusted("com.example.gone", RuleId.R02, trusted = false)
        assertEquals(listOf(b to RuleId.R01, a to RuleId.R17), repository.trusts.first().map { it.packageName to it.rule })
    }

    @Test
    fun `信任列表 - 已经卸载的 App 带着卸载前的名称 - 记录还在的用记录里的，记录清掉了的从变化记录里找`() = runBlocking {
        packages.result = Reading.Ok(listOf(app(a, 10_001), app(b, 10_002)))
        refresh()
        // b 卸载了: 它的记录还留着（带着卸载时间）。卸载以后在它的详情页里标了信任。
        now += HOUR
        packages.result = Reading.Ok(listOf(app(a, 10_001)))
        refresh()
        repository.setTrusted(b, RuleId.R17, trusted = true)
        // 另一个包: 本 App 已经没有它的记录，只有变化记录里还留着卸载时记下的基本信息。
        val gone = app("com.example.gone", 10_009).app.copy(label = "Former Name")
        val removed = ChangeEvent.Removed(gone)
        db.feedDao().insertChanges(
            listOf(ChangeEventEntity(snapshotId = 1, time = now, packageName = gone.packageName, type = ChangeEventCodec.type(removed), detailJson = ChangeEventCodec.encode(removed))),
        )
        db.feedDao().insertTrust(TrustEntity(gone.packageName, "R02", 5))

        val trusts = repository.trusts.first()
        assertEquals(
            listOf(Triple("com.example.gone", "Former Name", false), Triple(b, "Label $b", true)),
            trusts.map { Triple(it.packageName, it.app?.label, it.recorded) },
        )
        assertEquals(listOf(true, true), trusts.map { it.removed })
    }

    @Test
    fun `提示 - 带着信任标记；标记可以加可以取消；读不懂的行跳过`() = runBlocking {
        // 不是从应用商店装的: 命中 R17。
        packages.result = Reading.Ok(listOf(app(a, 10_001, installer = null)))
        refresh()
        val finding = repository.findings.first().single()
        assertEquals(Triple(a, RuleId.R17, false), Triple(finding.finding.packageName, finding.finding.rule, finding.trusted))
        assertEquals(now to now, finding.firstSeen to finding.lastSeen)
        assertTrue(finding.finding.evidence.isNotEmpty())

        repository.setTrusted(a, RuleId.R17, trusted = true)
        repository.setTrusted(a, RuleId.R17, trusted = true)
        assertEquals(true, repository.findings.first().single().trusted)
        // 刷新不会清掉信任标记。
        now += HOUR
        refresh()
        assertEquals(true, repository.findings.first().single().trusted)
        repository.setTrusted(a, RuleId.R17, trusted = false)
        assertEquals(false, repository.findings.first().single().trusted)

        db.feedDao().upsertFindings(
            listOf(
                FindingEntity(a, "R99", "HIGH", "[]", 1, 1),
                FindingEntity(a, "R01", "FUTURE", "[]", 1, 1),
                FindingEntity(a, "R02", "HIGH", "{broken", 1, 1),
            ),
        )
        assertEquals(listOf(RuleId.R17), repository.findings.first().map { it.finding.rule })
    }
}
