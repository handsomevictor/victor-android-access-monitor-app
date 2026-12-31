package io.github.handsomevictor.accessmonitor.data.refresh

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.catalog.PackageCatalog
import io.github.handsomevictor.accessmonitor.core.json.ChangeEventCodec
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpEvent
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.model.UsageDay
import io.github.handsomevictor.accessmonitor.core.rules.AppFacts
import io.github.handsomevictor.accessmonitor.core.rules.RuleEngine
import io.github.handsomevictor.accessmonitor.core.rules.TimedChange
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.DAY
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.HOUR
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.MINUTE
import io.github.handsomevictor.accessmonitor.data.db.MonitorDatabase
import io.github.handsomevictor.accessmonitor.data.db.TrustEntity
import io.github.handsomevictor.accessmonitor.data.gateway.FakeAppOpsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeNetStatsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakePackageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeSpecialAccessGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeUsageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.PackageGateway
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 刷新流程，用假网关和内存里的数据库测。 */
@RunWith(AndroidJUnit4::class)
class RefreshPipelineTest {

    private lateinit var db: MonitorDatabase
    private val packages = FakePackageGateway()
    private val special = FakeSpecialAccessGateway()
    private val appOps = FakeAppOpsGateway()
    private val net = FakeNetStatsGateway()
    private val usage = FakeUsageGateway()

    /** 第 100 天（UTC）的上午 10 点。 */
    private val day0 = 100 * DAY
    private var now = day0 + 10 * HOUR

    private val camera = "android.permission.CAMERA"
    private val contacts = "android.permission.READ_CONTACTS"
    private val a = "com.example.a"
    private val b = "com.example.b"
    private val c = "com.example.c"

    @Before
    fun open() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MonitorDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun close() {
        db.close()
    }

    private fun pipeline(packageGateway: PackageGateway = packages, dispatcher: CoroutineDispatcher = Dispatchers.Unconfined) =
        RefreshPipeline(db, packageGateway, special, appOps, net, usage, clock = { now }, dispatcher = dispatcher)

    private fun refresh(trigger: RefreshTrigger = RefreshTrigger.MANUAL): RefreshResult =
        runBlocking { (pipeline().refresh(trigger) as RefreshOutcome.Done).result }

    private fun app(
        name: String,
        uid: Int = 10_000 + name.last().code,
        version: Long = 1,
        signers: Set<String> = setOf("aa11"),
        permissions: Map<String, Boolean> = emptyMap(),
    ) = AppState(
        AppRecord(
            packageName = name,
            uid = uid,
            label = name,
            versionCode = version,
            versionName = "v$version",
            isSystem = false,
            hasLauncher = true,
            // 从应用商店装的: 不命中"安装来源不是商店"那条规则（R17），测试里只看要测的规则。
            installer = PackageCatalog.STORE_INSTALLERS.first(),
            signingSha256 = signers,
            targetSdk = 35,
            firstInstall = 1_000,
            lastUpdate = 1_000 + version,
        ),
        permissions.mapValues { PermissionState(it.value, Protection.DANGEROUS) },
    )

    private fun install(vararg apps: AppState) {
        packages.result = Reading.Ok(apps.toList())
    }

    private fun changes(): List<ChangeEvent> = db.feedDao().changesSince(0).map { ChangeEventCodec.decode(it.detailJson) }

    private fun findingRules(packageName: String): Set<String> =
        db.feedDao().findings().filter { it.packageName == packageName }.mapTo(HashSet()) { it.ruleId }

    private fun read(source: String) = db.stateDao().readStates().single { it.source == source }

    private fun totalChanges(): Int = db.openHelper.writableDatabase.query("SELECT total_changes()").use {
        check(it.moveToFirst())
        it.getInt(0)
    }

    /** 一条"先记下每个 App 收到的事实，再照常算规则"的流程。 */
    private fun recording(seen: MutableMap<String, AppFacts>): () -> Unit {
        val engine = RuleEngine()
        val recorder = RefreshPipeline(
            db, packages, special, appOps, net, usage,
            rules = { facts ->
                seen[facts.state.app.packageName] = facts
                engine.evaluate(facts)
            },
            clock = { now },
            dispatcher = Dispatchers.Unconfined,
        )
        return { runBlocking { check(recorder.refresh(RefreshTrigger.MANUAL) is RefreshOutcome.Done) } }
    }

    // ---------------------------------------------------------------- 交给规则的事实

    @Test
    fun `每个 App 只拿到自己的记录 - 变化、访问、时间线、未授予时间、流量都不串到别的 App 上`() {
        val seen = HashMap<String, AppFacts>()
        val run = recording(seen)
        // a: 相机关着。b: 相机开着、通讯录关着。c: 什么权限都没有。
        // a 和 b 每一类记录都各有各的: 这样谁拿到对方的都看得出来。
        install(app(a, permissions = mapOf(camera to false)), app(b, permissions = mapOf(camera to true, contacts to false)), app(c))
        appOps.result = Reading.Ok(emptyMap())
        net.result = Reading.Ok(emptyList())
        usageUpTo()
        run()

        now += HOUR
        val today = Math.floorDiv(now, DAY) * DAY
        // a 更新到版本 2 并用了相机；b 更新到版本 3 并用了麦克风；c 什么都没发生。a 和 b 各有各的流量。
        install(app(a, version = 2, permissions = mapOf(camera to false)), app(b, version = 3, permissions = mapOf(camera to true, contacts to false)), app(c))
        appOps.result = Reading.Ok(
            mapOf(
                a to mapOf(OpCatalog.CAMERA to OpAccess(OpMode.IGNORED, lastAccessBackground = now - 10 * MINUTE)),
                b to mapOf(OpCatalog.RECORD_AUDIO to OpAccess(OpMode.ALLOWED, lastAccessForeground = now - 5 * MINUTE)),
            ),
        )
        net.result = Reading.Ok(
            listOf(
                NetUsage(app(a).app.uid, today, now, NetworkType.WIFI, rxForeground = 100),
                NetUsage(app(b).app.uid, today, now, NetworkType.WIFI, rxBackground = 7),
            ),
        )
        // b 半小时前被打开过；a 和 c 没有。
        val opened = now - 30 * MINUTE
        usageUpTo(UsageDay(b, today, now, 60_000, lastUsed = opened))
        run()
        checkOwnFacts(seen, opened)

        // 再刷新一次，什么都没变: 这时变化记录和时间线是从数据库里读回来的，照样不能串。
        now += HOUR
        seen.clear()
        usageUpTo(UsageDay(b, today, now, 60_000, lastUsed = opened))
        run()
        check(db.feedDao().changesSince(0).isNotEmpty() && db.opsDao().eventsSince(0).size == 2)
        checkOwnFacts(seen, opened)

        // 结果也对得上: 只有 a 是"权限关着却在访问"。
        assertTrue("R19" in findingRules(a))
        assertTrue("R19" !in findingRules(b))
        assertTrue("R19" !in findingRules(c))
    }

    private fun checkOwnFacts(seen: Map<String, AppFacts>, opened: Long) {
        val (fa, fb, fc) = listOf(a, b, c).map(seen::getValue)
        // a 有两条（更新、首次后台访问），b 有一条（更新）。每个 App 拿到的必须全是自己的，条数也对。
        fun owners(facts: AppFacts) = facts.recentChanges.map { it.event.packageName }
        fun updates(facts: AppFacts) = facts.recentChanges.map { it.event }.filterIsInstance<ChangeEvent.Updated>().map { it.new.versionCode }
        assertEquals(listOf(a, a), owners(fa))
        assertEquals("a 的更新是它自己的那一条（到版本 2）", listOf(2L), updates(fa))
        assertEquals(listOf(b), owners(fb))
        assertEquals("b 的更新是它自己的那一条（到版本 3）", listOf(3L), updates(fb))
        assertEquals(emptyList<TimedChange>(), fc.recentChanges)

        assertEquals(setOf(OpCatalog.CAMERA), fa.ops!!.keys)
        assertEquals(setOf(OpCatalog.RECORD_AUDIO), fb.ops!!.keys)
        assertEquals("没有访问记录的 App 拿到的是空的，不是别人的", emptySet<String>(), fc.ops!!.keys)

        assertEquals(listOf(a to OpCatalog.CAMERA), fa.opEvents.map { it.packageName to it.op })
        assertEquals(listOf(b to OpCatalog.RECORD_AUDIO), fb.opEvents.map { it.packageName to it.op })
        assertEquals(emptyList<OpEvent>(), fc.opEvents)

        assertEquals(setOf(camera), fa.deniedSince.keys)
        assertEquals("b 的相机是开着的: 不能拿到 a 的未授予时间", setOf(contacts), fb.deniedSince.keys)
        assertEquals(emptySet<String>(), fc.deniedSince.keys)

        assertEquals(listOf(100L), fa.usage!!.net.map { it.total })
        assertEquals(listOf(7L), fb.usage!!.net.map { it.total })
        assertEquals(emptyList<Long>(), fc.usage!!.net.map { it.total })

        assertNull("a 没被打开过: 不能拿到 b 的最近使用时间", fa.usage!!.lastUsed)
        assertEquals(opened, fb.usage!!.lastUsed)
        assertNull(fc.usage!!.lastUsed)
        assertEquals(listOf(b), fb.usage!!.days.map { it.packageName }.distinct())
        assertEquals(emptyList<UsageDay>(), fa.usage!!.days)
    }

    @Test
    fun `开始看着一个 App 的时间不早于第一次见到它 - 后装的 App 从装上那一刻算`() {
        val seen = HashMap<String, AppFacts>()
        val run = recording(seen)
        install(app(a))
        special.result = mapOf(SpecialAccessType.DEFAULT_SMS to Reading.Ok(emptySet()))
        run()
        val start = now
        assertEquals(start, seen.getValue(a).specialAccessSince)

        now += 3 * DAY
        install(app(a), app(b))
        run()
        assertEquals("一直看着的 App: 从连续读到的开头算", start, seen.getValue(a).specialAccessSince)
        assertEquals("后装的 App: 装上之前它发过什么短信我们没看着", now, seen.getValue(b).specialAccessSince)
    }

    // ---------------------------------------------------------------- 基线和无变化

    @Test
    fun `第一次刷新是起点 - 存下状态，不产生变化记录`() {
        install(app(a, permissions = mapOf(camera to false)), app(b))
        special.result = mapOf(SpecialAccessType.DEFAULT_SMS to Reading.Ok(setOf(b)))
        val result = refresh(RefreshTrigger.OPEN)

        assertEquals(now, result.time)
        assertEquals(0, result.changes)
        assertEquals(emptyList<ChangeEvent>(), changes())
        assertEquals(listOf(a, b), db.stateDao().apps().map { it.packageName })
        assertEquals(listOf(now, now), db.stateDao().apps().map { it.firstSeen })
        assertEquals(listOf(b to "DEFAULT_SMS"), db.stateDao().specialAccess().map { it.packageName to it.type })
        assertEquals(listOf(Triple(a, camera, now)), db.stateDao().permissionSeen().map { Triple(it.packageName, it.permission, it.deniedSince) })
        assertEquals(mapOf("permission_seen" to 1, "app" to 2, "permission_state" to 1, "special_access" to 1), result.written)
        assertEquals("open", db.feedDao().latestSnapshot()!!.trigger)
        assertEquals(1, db.feedDao().snapshotCount())

        // 读取情况: 读到了的记下时间；没读到的带原因。
        assertEquals(setOf(Sources.APP_OPS, Sources.NET, Sources.USAGE), result.unavailable.keys)
        val packagesRead = read(Sources.PACKAGES)
        assertEquals(Triple(now, now, null), Triple(packagesRead.lastOk, packagesRead.okSince, packagesRead.reason))
        val opsRead = read(Sources.APP_OPS)
        assertEquals(Triple(null, null, "NOT_GRANTED"), Triple(opsRead.lastOk, opsRead.okSince, opsRead.reason))
        assertEquals(4 + SpecialAccessType.entries.size, db.stateDao().readStates().size)
        assertEquals("已知记录传给了网关", emptyMap<String, AppRecord>(), packages.lastKnown)
    }

    @Test
    fun `记下最近一次跑完的刷新用了多久；没跑完的不记`() {
        install(app(a))
        var nanos = 0L
        // 假的计时器: 每问一次走 250 毫秒。一次刷新问两次（开始、结束）。
        val timed = RefreshPipeline(db, packages, special, appOps, net, usage, clock = { now }, dispatcher = Dispatchers.Unconfined, nanoTime = { nanos.also { nanos += 250_000_000 } })
        assertNull("还没刷新过", timed.lastDurationMs)
        runBlocking { check(timed.refresh(RefreshTrigger.MANUAL) is RefreshOutcome.Done) }
        assertEquals(250L, timed.lastDurationMs)

        // 整个失败的一次不改这个数。
        val broken = RefreshPipeline(db, packages, special, appOps, net, usage, rules = { error("规则坏了") }, clock = { now }, dispatcher = Dispatchers.Unconfined)
        val failed = runCatching { runBlocking { broken.refresh(RefreshTrigger.MANUAL) } }
        assertTrue(failed.isFailure)
        assertNull(broken.lastDurationMs)
    }

    @Test
    fun `没有变化时不重写数据库 - 只记一行快照和各数据源的读取情况`() {
        install(app(a, permissions = mapOf(camera to false)), app(b))
        special.result = mapOf(SpecialAccessType.ACCESSIBILITY to Reading.Ok(setOf(a)))
        appOps.result = Reading.Ok(mapOf(a to mapOf(OpCatalog.CAMERA to OpAccess(OpMode.ALLOWED, lastAccessForeground = now - HOUR))))
        net.result = Reading.Ok(listOf(NetUsage(10_097, day0 - DAY + 2 * HOUR, day0 - DAY + 4 * HOUR, NetworkType.WIFI, txBackground = 500)))
        usage.result = Reading.Ok(listOf(UsageDay(a, day0, day0 + 9 * HOUR, foregroundMs = 60_000, lastUsed = day0 + 9 * HOUR)))
        val first = refresh()
        // 第一次每张表都写了（开着无障碍的 App 有一条提示）。
        assertEquals(setOf("permission_seen", "op_last", "op_event", "net_daily", "usage_daily", "finding", "app", "permission_state", "special_access"), first.written.keys)
        val findings = db.feedDao().findings()
        check(findings.isNotEmpty())
        assertEquals(emptyMap<String, Reading.Unavailable>(), first.unavailable)

        now += MINUTE
        val before = totalChanges()
        val second = refresh()
        assertEquals(emptyMap<String, Int>(), second.written)
        assertEquals(0, second.changes)
        assertEquals(2, db.feedDao().snapshotCount())
        assertEquals("数据库实际改动的行数: 1 行快照 + 每个数据源 1 行读取情况", 1 + 4 + SpecialAccessType.entries.size, totalChanges() - before)
        assertEquals("提示一行都没动（连最后看到的时间也没改）", findings, db.feedDao().findings())
        assertEquals("第二次把已知记录传给了网关", setOf(a, b), packages.lastKnown.keys)
        // 连续读到: 开头的时间不变，最近读到的时间更新。
        assertEquals(now - MINUTE to now, read(Sources.PACKAGES).let { it.okSince to it.lastOk })
    }

    // ---------------------------------------------------------------- 变化

    @Test
    fun `安装、更新、权限变化、卸载、重装都记成变化`() {
        install(app(a, permissions = mapOf(camera to false)), app(b, permissions = mapOf(camera to true)))
        special.result = mapOf(SpecialAccessType.ACCESSIBILITY to Reading.Ok(setOf(b)))
        check(refresh().changes == 0)
        val first = now

        now += HOUR
        install(app(a, version = 2, permissions = mapOf(camera to true)), app(c))
        special.result = emptyMap()
        db.feedDao().insertTrust(TrustEntity(b, "R17", now))
        val result = refresh()
        assertEquals("卸载时信任标记也清掉: 以后同名的包再装上，不该自动被信任", emptyList<TrustEntity>(), db.feedDao().trusts())
        assertEquals(1, result.written["trust"])
        val events = changes()
        assertEquals(4, result.changes)
        assertEquals(
            listOf("Updated:$a", "PermissionChanged:$a", "Removed:$b", "Installed:$c"),
            events.map { "${it::class.simpleName}:${it.packageName}" },
        )
        val rows = db.feedDao().changesSince(0)
        assertTrue(rows.all { it.time == now && it.snapshotId == db.feedDao().latestSnapshot()!!.id })
        assertEquals("种类单独存一列，筛选用", events.map(ChangeEventCodec::type), rows.map { it.type })
        assertEquals(4, rows.map { it.type }.toSet().size)
        // 卸载的 App: 留着基本信息并标上时间，当前状态清掉。
        val removed = db.stateDao().app(b)!!
        assertEquals(now, removed.removedAt)
        assertEquals(emptyList<String>(), db.stateDao().permissionsOf(b).map { it.permission })
        assertEquals(emptyList<String>(), db.stateDao().specialAccess().map { it.packageName })
        assertEquals(first, db.stateDao().app(a)!!.firstSeen)
        assertEquals(now, db.stateDao().app(c)!!.firstSeen)
        assertEquals("权限授予了，就不再记未授予的时间", emptyList<String>(), db.stateDao().permissionSeen().map { it.packageName })

        // 重装: 记成新安装，从现在重新算第一次见到的时间。
        now += HOUR
        install(app(a, version = 2, permissions = mapOf(camera to true)), app(c), app(b))
        assertEquals(1, refresh().changes)
        assertEquals("Installed:$b", changes().last().let { "${it::class.simpleName}:${it.packageName}" })
        assertEquals(now to null, db.stateDao().app(b)!!.let { it.firstSeen to it.removedAt })
    }

    @Test
    fun `这次没读到签名时沿用上一次的；之后换了签名能发现`() {
        install(app(a, signers = setOf("aa11")))
        check(refresh().changes == 0)

        now += HOUR
        install(app(a, signers = emptySet()))
        val unread = refresh()
        assertEquals(0, unread.changes)
        assertEquals(emptyMap<String, Int>(), unread.written)
        assertEquals("aa11", db.stateDao().app(a)!!.signingSha256)

        now += HOUR
        install(app(a, version = 2, signers = setOf("bb22")))
        check(refresh().changes == 2)
        val change = changes().filterIsInstance<ChangeEvent.SignatureChanged>().single()
        assertEquals(setOf("aa11") to setOf("bb22"), change.old to change.new)
        assertEquals("bb22", db.stateDao().app(a)!!.signingSha256)
        assertTrue("换签名的提示（R04）", "R04" in findingRules(a))
    }

    @Test
    fun `特殊权限 - 第一次读到是起点不算变化；读不到时沿用上一次的；之后的变化照常记`() {
        install(app(a))
        special.result = mapOf(SpecialAccessType.ACCESSIBILITY to Reading.Unavailable(Reading.Reason.FAILED, "x"))
        check(refresh().changes == 0)
        assertEquals("FAILED" to "x", read(Sources.special(SpecialAccessType.ACCESSIBILITY)).let { it.reason to it.detail })

        now += HOUR
        special.result = mapOf(SpecialAccessType.ACCESSIBILITY to Reading.Ok(setOf(a)))
        assertEquals("第一次读到这一种", 0, refresh().changes)
        assertEquals(listOf(a to "ACCESSIBILITY"), db.stateDao().specialAccess().map { it.packageName to it.type })

        now += HOUR
        special.result = mapOf(SpecialAccessType.ACCESSIBILITY to Reading.Unavailable(Reading.Reason.FAILED))
        assertEquals("读不到: 不当成关掉了", 0, refresh().changes)
        assertEquals(1, db.stateDao().specialAccess().size)
        assertNull(read(Sources.special(SpecialAccessType.ACCESSIBILITY)).okSince)

        now += HOUR
        special.result = emptyMap()
        assertEquals(1, refresh().changes)
        assertEquals(ChangeEvent.SpecialAccessChanged(a, SpecialAccessType.ACCESSIBILITY, enabled = false), changes().single())
        assertEquals(0, db.stateDao().specialAccess().size)
        assertEquals("重新读到: 连续读到的开头从现在重新算", now, read(Sources.special(SpecialAccessType.ACCESSIBILITY)).okSince)
    }

    // ---------------------------------------------------------------- 某一步失败

    @Test
    fun `App 列表读不到时不当成全部卸载，其余数据源照常读`() {
        install(app(a), app(b))
        check(refresh().changes == 0)
        val first = now

        for (failed in listOf<Reading<List<AppState>>>(Reading.Unavailable(Reading.Reason.FAILED, "boom"), Reading.Ok(emptyList()))) {
            now += HOUR
            packages.result = failed
            special.result = mapOf(SpecialAccessType.ACCESSIBILITY to Reading.Ok(setOf(a)))
            appOps.result = Reading.Ok(mapOf(a to mapOf(OpCatalog.CAMERA to OpAccess(OpMode.ALLOWED, lastAccessForeground = now - MINUTE))))
            val result = refresh()
            assertEquals(Reading.Reason.FAILED, result.unavailable.getValue(Sources.PACKAGES).reason)
            assertEquals(listOf(null, null), db.stateDao().apps().map { it.removedAt })
            assertTrue(changes().none { it is ChangeEvent.Removed })
            assertEquals("最近一次读到的时间不变", first, read(Sources.PACKAGES).lastOk)
            assertNull(read(Sources.PACKAGES).okSince)
            // 其余照常: 特殊权限的变化记下来了，访问记录也存了。
            assertEquals(1, db.stateDao().specialAccess().size)
            assertEquals(now - MINUTE, db.opsDao().opLast().single().lastAccessFg)
            special.result = emptyMap()
        }
        assertEquals("空列表的原因", "empty", read(Sources.PACKAGES).detail)
    }

    @Test
    fun `网关抛异常时只跳过那一个数据源`() {
        install(app(a))
        check(refresh().changes == 0)
        now += HOUR
        packages.failure = IllegalStateException("x")
        special.failure = IllegalStateException("x")
        appOps.failure = IllegalArgumentException("x")
        net.failure = IllegalStateException("x")
        usage.failure = UnsupportedOperationException("x")
        val result = refresh()
        assertEquals(4 + SpecialAccessType.entries.size, result.unavailable.size)
        assertTrue(result.unavailable.values.all { it.reason == Reading.Reason.FAILED })
        assertEquals("IllegalArgumentException", result.unavailable.getValue(Sources.APP_OPS).detail)
        assertEquals("UnsupportedOperationException", read(Sources.USAGE).detail)
        assertEquals(2, db.feedDao().snapshotCount())
        assertEquals(listOf(a), db.stateDao().apps().map { it.packageName })
    }

    // ---------------------------------------------------------------- 访问记录和时间线

    @Test
    fun `访问记录 - 时间变新就记进时间线；第一次读到时不报首次后台访问，之后新出现的才报，只报一次`() {
        fun ops(vararg entries: Pair<String, OpAccess>) {
            appOps.result = Reading.Ok(mapOf(a to entries.toMap(), "com.example.notinstalled" to mapOf(OpCatalog.CAMERA to OpAccess(OpMode.ALLOWED, lastAccessBackground = 5))))
        }
        install(app(a))
        check(refresh().changes == 0)

        // 刚拿到授权，第一次读到: 已有的后台访问是起点。
        now += HOUR
        ops(OpCatalog.FINE_LOCATION to OpAccess(OpMode.ALLOWED, lastAccessBackground = now - 30 * MINUTE))
        assertEquals(0, refresh().changes)
        assertEquals(listOf(Triple(a, OpCatalog.FINE_LOCATION, now - 30 * MINUTE)), db.opsDao().eventsSince(0).map { Triple(it.packageName, it.op, it.time) })
        assertEquals("没装的包名不存", listOf(a), db.opsDao().opLast().map { it.packageName })

        // 新出现的后台相机访问: 首次。位置以前有过，不报。
        now += HOUR
        ops(
            OpCatalog.FINE_LOCATION to OpAccess(OpMode.ALLOWED, lastAccessBackground = now - 10 * MINUTE),
            OpCatalog.CAMERA to OpAccess(OpMode.ALLOWED, lastAccessBackground = now - 20 * MINUTE, lastAccessForeground = now - 40 * MINUTE),
        )
        assertEquals(1, refresh().changes)
        assertEquals(ChangeEvent.FirstBackgroundAccess(a, DataCategory.CAMERA, OpCatalog.CAMERA, now - 20 * MINUTE), changes().single())
        assertEquals(4, db.opsDao().eventsSince(0).size)

        // 相机再访问一次: 记进时间线，但不再报首次。
        now += HOUR
        ops(
            OpCatalog.FINE_LOCATION to OpAccess(OpMode.ALLOWED, lastAccessBackground = now - 70 * MINUTE),
            OpCatalog.CAMERA to OpAccess(OpMode.ALLOWED, lastAccessBackground = now - 5 * MINUTE, lastAccessForeground = now - 100 * MINUTE),
        )
        val third = refresh()
        assertEquals(0, third.changes)
        assertEquals(5, db.opsDao().eventsSince(0).size)
        assertEquals(mapOf("op_last" to 1, "op_event" to 1), third.written.filterKeys { it.startsWith("op_") })
    }

    // ---------------------------------------------------------------- 规则的端到端

    /** 让使用情况的记录连续到现在: 桌面每天都有记录。 */
    private fun usageUpTo(vararg extra: UsageDay) {
        val launcher = "com.example.launcher"
        val today = Math.floorDiv(now, DAY) * DAY
        usage.result = Reading.Ok(listOf(UsageDay(launcher, today - DAY, today, 1_000, lastUsed = today - HOUR), UsageDay(launcher, today, now, 1_000, lastUsed = now)) + extra)
    }

    @Test
    fun `R19 - 权限关着却有访问并且中间没打开过就报；App 列表没读到时不拿旧状态下结论`() {
        install(app(a, permissions = mapOf(camera to false)))
        appOps.result = Reading.Ok(emptyMap())
        usageUpTo()
        check(refresh().changes == 0)
        val deniedSince = now
        assertEquals(emptySet<String>(), findingRules(a))

        now += 2 * HOUR
        appOps.result = Reading.Ok(mapOf(a to mapOf(OpCatalog.CAMERA to OpAccess(OpMode.IGNORED, lastAccessBackground = deniedSince + HOUR))))
        usageUpTo()
        check(refresh().written.getValue("finding") >= 1)
        assertTrue("R19" in findingRules(a))
        val finding = db.feedDao().findings().single { it.ruleId == "R19" }
        assertEquals(now to now, finding.firstSeen to finding.lastSeen)
        assertTrue(finding.evidenceJson.contains(camera))

        // App 列表这次没读到（用户可能刚把权限打开了）: 提示保持原样，不新增也不删除。
        now += HOUR
        packages.result = Reading.Unavailable(Reading.Reason.FAILED)
        appOps.result = Reading.Ok(mapOf(a to mapOf(OpCatalog.CAMERA to OpAccess(OpMode.IGNORED, lastAccessBackground = now - MINUTE))))
        usageUpTo()
        val stale = refresh()
        assertNull(stale.written["finding"])
        assertEquals(finding, db.feedDao().findings().single { it.ruleId == "R19" })

        // 权限打开了: 提示消失。
        now += HOUR
        install(app(a, permissions = mapOf(camera to true)))
        usageUpTo()
        check(refresh().changes == 1)
        assertTrue("R19" !in findingRules(a))
    }

    @Test
    fun `R19 - 中间打开过 App 或者不知道有没有打开过就不报`() {
        install(app(a, permissions = mapOf(camera to false)), app(b, permissions = mapOf(camera to false)))
        appOps.result = Reading.Ok(emptyMap())
        usageUpTo()
        check(refresh().changes == 0)
        val deniedSince = now

        now += 2 * HOUR
        val access = OpAccess(OpMode.IGNORED, lastAccessBackground = deniedSince + HOUR)
        appOps.result = Reading.Ok(mapOf(a to mapOf(OpCatalog.CAMERA to access), b to mapOf(OpCatalog.CAMERA to access)))
        // a 在这期间被打开过（可能点了"仅这一次"）。b 没有。
        usageUpTo(UsageDay(a, day0, now, foregroundMs = 5_000, lastUsed = deniedSince + 30 * MINUTE))
        assertEquals("两个 App 各有一条首次后台用相机", 2, refresh().changes)
        assertTrue("R19" !in findingRules(a))
        assertTrue("R19" in findingRules(b))

        // 使用情况读不到了: 不知道，b 的提示也撤掉。
        now += HOUR
        usage.result = Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        check(refresh().changes == 0)
        assertTrue("R19" !in findingRules(b))
    }

    @Test
    fun `R19 - 使用记录有缺口时只看缺口之后的访问，缺口之后照样能报`() {
        val launcher = "com.example.launcher"
        install(app(a, permissions = mapOf(camera to false)))
        appOps.result = Reading.Ok(emptyMap())
        usageUpTo()
        check(refresh().changes == 0)
        val deniedSince = now

        // 5 天没有使用记录（比如本 App 这几天没能刷新，系统那边的旧记录也没了）。这期间有一次访问。
        now += 5 * DAY
        val today = Math.floorDiv(now, DAY) * DAY
        usage.result = Reading.Ok(listOf(UsageDay(launcher, today, now, 1_000, lastUsed = now)))
        appOps.result = Reading.Ok(mapOf(a to mapOf(OpCatalog.CAMERA to OpAccess(OpMode.IGNORED, lastAccessBackground = deniedSince + 2 * DAY))))
        check(refresh().changes == 1)
        assertTrue("缺口里的访问: 那几天用户有没有打开过 App 不知道，不报", "R19" !in findingRules(a))

        // 缺口之后的访问: 权限从更早就一直关着，这段时间也没打开过，报。
        now += HOUR
        usage.result = Reading.Ok(listOf(UsageDay(launcher, today, now, 1_000, lastUsed = now)))
        appOps.result = Reading.Ok(mapOf(a to mapOf(OpCatalog.CAMERA to OpAccess(OpMode.IGNORED, lastAccessBackground = now - 10 * MINUTE))))
        check(refresh().changes == 0)
        assertTrue("R19" in findingRules(a))
    }

    @Test
    fun `R20 - 只算开始看着它之后发的短信；默认短信应用读不到过一次就重新算`() {
        fun sent(time: Long) {
            appOps.result = Reading.Ok(mapOf(a to mapOf(OpCatalog.SEND_SMS to OpAccess(OpMode.ALLOWED, lastAccessBackground = time))))
        }
        install(app(a), app(b))
        special.result = mapOf(SpecialAccessType.DEFAULT_SMS to Reading.Ok(setOf(b)))
        sent(now - HOUR)
        check(refresh().changes == 0)
        val since = now
        assertTrue("开始看之前发的: 不报", "R20" !in findingRules(a))

        now += HOUR
        sent(since + 30 * MINUTE)
        check(refresh().changes == 0)
        assertTrue("开始看之后发的: 报", "R20" in findingRules(a))

        // 默认短信应用有一次没读到。之后重新读到时，从那时起重新算。
        now += HOUR
        special.result = mapOf(SpecialAccessType.DEFAULT_SMS to Reading.Unavailable(Reading.Reason.FAILED))
        check(refresh().changes == 0)
        assertTrue("读不到的那一次: 不下结论", "R20" !in findingRules(a))
        now += HOUR
        special.result = mapOf(SpecialAccessType.DEFAULT_SMS to Reading.Ok(setOf(b)))
        check(refresh().changes == 0)
        assertTrue("重新读到: 之前发的不算", "R20" !in findingRules(a))
    }

    @Test
    fun `R20 - 默认电话应用发短信不报；这次没读到谁是默认电话应用就不下结论`() {
        fun sent(time: Long) {
            appOps.result = Reading.Ok(mapOf(a to mapOf(OpCatalog.SEND_SMS to OpAccess(OpMode.ALLOWED, lastAccessBackground = time))))
        }
        install(app(a), app(b))
        special.result = mapOf(SpecialAccessType.DEFAULT_SMS to Reading.Ok(setOf(b)), SpecialAccessType.DEFAULT_DIALER to Reading.Ok(setOf(a)))
        appOps.result = Reading.Ok(emptyMap())
        check(refresh().changes == 0)
        val since = now

        now += HOUR
        sent(since + 30 * MINUTE)
        refresh()
        assertTrue("a 是默认电话应用: 不报", "R20" !in findingRules(a))

        // 谁是默认电话应用有一次没读到: 不下结论。重新读到以后从那时起重新算。
        now += HOUR
        special.result = mapOf(
            SpecialAccessType.DEFAULT_SMS to Reading.Ok(setOf(b)),
            SpecialAccessType.DEFAULT_DIALER to Reading.Unavailable(Reading.Reason.FAILED),
        )
        refresh()
        assertTrue("没读到谁是默认电话应用: 不下结论", "R20" !in findingRules(a))

        // 重新读到，a 已经不是默认电话应用了。它在这之前发的短信不报，之后发的才报。
        now += HOUR
        special.result = mapOf(SpecialAccessType.DEFAULT_SMS to Reading.Ok(setOf(b)), SpecialAccessType.DEFAULT_DIALER to Reading.Ok(setOf(b)))
        refresh()
        val replaced = now
        assertTrue("被换掉之前发的: 不报", "R20" !in findingRules(a))
        now += HOUR
        sent(replaced + 30 * MINUTE)
        refresh()
        assertTrue("被换掉之后发的: 报", "R20" in findingRules(a))
    }

    @Test
    fun `R20 - 先比对再算规则，刚被换掉的默认短信应用在换掉之前发的短信不报`() {
        install(app(a), app(b))
        special.result = mapOf(SpecialAccessType.DEFAULT_SMS to Reading.Ok(setOf(a)))
        appOps.result = Reading.Ok(emptyMap())
        check(refresh().changes == 0)
        val first = now

        // a 当默认应用时发了短信，之后用户把默认换成了 b。这次刷新同时看到这两件事。
        now += HOUR
        special.result = mapOf(SpecialAccessType.DEFAULT_SMS to Reading.Ok(setOf(b)))
        appOps.result = Reading.Ok(mapOf(a to mapOf(OpCatalog.SEND_SMS to OpAccess(OpMode.ALLOWED, lastAccessForeground = first + 30 * MINUTE))))
        assertEquals("a 不再是默认，b 成为默认", 2, refresh().changes)
        assertTrue("R20" !in findingRules(a))

        // 被换掉之后又发: 报。
        val replaced = now
        now += HOUR
        appOps.result = Reading.Ok(mapOf(a to mapOf(OpCatalog.SEND_SMS to OpAccess(OpMode.ALLOWED, lastAccessForeground = replaced + 30 * MINUTE))))
        check(refresh().changes == 0)
        assertTrue("R20" in findingRules(a))
    }

    // ---------------------------------------------------------------- 流量和使用情况

    @Test
    fun `流量 - 第一次往回读 14 天，之后从上次读到的那一天读起；按 UTC 的天合计；没变的不重写`() {
        install(app(a, uid = 10_001))
        net.result = Reading.Ok(
            listOf(
                NetUsage(10_001, day0 - DAY + 2 * HOUR, day0 - DAY + 4 * HOUR, NetworkType.WIFI, txBackground = 500, rxForeground = 7),
                NetUsage(10_001, day0 - DAY + 6 * HOUR, day0 - DAY + 8 * HOUR, NetworkType.WIFI, txBackground = 700),
                NetUsage(10_001, day0 + 2 * HOUR, day0 + 4 * HOUR, NetworkType.MOBILE, rxBackground = 9),
            ),
        )
        usage.result = Reading.Ok(emptyList())
        val first = refresh()
        assertEquals(14, net.queries.size)
        assertEquals((day0 - 13 * DAY) until (day0 - 12 * DAY), net.queries.first())
        assertEquals("今天只问到现在", day0 until now, net.queries.last())
        assertEquals(2, first.written["net_daily"])
        assertEquals(
            listOf(Triple(day0 - DAY, "WIFI", 1_200L), Triple(day0, "MOBILE", 0L)),
            db.usageDao().netSince(0).map { Triple(it.day, it.network, it.txBg) },
        )
        assertEquals(7L, db.usageDao().netSince(0).first().rxFg)
        assertEquals(listOf((now - 30 * DAY) until now), usage.queries)

        // 过了一天多: 从上次读到的那一天重读（那天当时还没过完）。数字没变的行不重写。
        net.queries.clear()
        usage.queries.clear()
        val previous = now
        now += DAY + HOUR
        val second = refresh()
        assertEquals(listOf(day0 until day0 + DAY, (day0 + DAY) until now), net.queries)
        assertNull(second.written["net_daily"])
        assertEquals("使用情况往上次之前多读两天", listOf((previous - 2 * DAY) until now), usage.queries)

        // 很久没刷新: 最多往回读 14 天。
        net.queries.clear()
        now += 40 * DAY
        check(refresh().changes == 0)
        assertEquals(14, net.queries.size)
    }

    @Test
    fun `流量读到一半失败 - 整个算读不到，不存半截`() {
        install(app(a, uid = 10_001))
        net.result = Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        val result = refresh()
        assertEquals(1, net.queries.size)
        assertEquals(Reading.Reason.NOT_GRANTED, result.unavailable.getValue(Sources.NET).reason)
        assertEquals(0, db.usageDao().netSince(0).size)
    }

    // ---------------------------------------------------------------- 不并发、可取消

    // ---------------------------------------------------------------- 给通知用的结果

    @Test
    fun `结果里带着新增的变化和这次新出现的提示 - 起点不算，还在的不算，消失以后又出现的算`() {
        // b 不是从商店装的: 第一次刷新就命中"安装来源不是商店"（R17）。
        val sideloaded = app(b).let { it.copy(app = it.app.copy(installer = null)) }
        install(app(a, permissions = mapOf(camera to false)), sideloaded)
        appOps.result = Reading.Ok(emptyMap())
        usageUpTo()
        val first = refresh()
        assertTrue("R17" in findingRules(b))
        assertEquals("第一次刷新是起点: 没有变化", emptyList<ChangeEvent>(), first.events)
        assertEquals("第一次刷新是起点: 提示都不算新出现的", emptyList<Finding>(), first.newFindings)
        val deniedSince = now

        // a 在相机权限关着的时候访问了相机。
        now += 2 * HOUR
        val accessed = Reading.Ok(mapOf(a to mapOf(OpCatalog.CAMERA to OpAccess(OpMode.IGNORED, lastAccessBackground = deniedSince + HOUR))))
        appOps.result = accessed
        usageUpTo()
        val second = refresh()
        // 两条都是这次新出现的: 后台用了相机（R03），而且是在权限关着的时候（R19）。
        assertEquals(setOf(a to RuleId.R03, a to RuleId.R19), second.newFindings.mapTo(HashSet()) { it.packageName to it.rule })
        assertEquals(changes(), second.events)
        assertEquals(second.events.size, second.changes)
        assertTrue(second.events.any { it is ChangeEvent.FirstBackgroundAccess && it.packageName == a })

        // 什么都没变: 提示还在，但不是新出现的。
        now += HOUR
        usageUpTo()
        val third = refresh()
        assertEquals(emptyList<ChangeEvent>(), third.events)
        assertEquals(emptyList<Finding>(), third.newFindings)

        // 又访问了一次: 依据变了，提示还是同一条，不算新出现的。
        now += HOUR
        appOps.result = Reading.Ok(mapOf(a to mapOf(OpCatalog.CAMERA to OpAccess(OpMode.IGNORED, lastAccessBackground = now - MINUTE))))
        usageUpTo()
        val fourth = refresh()
        check(fourth.written.getValue("finding") >= 1)
        assertEquals(emptyList<Finding>(), fourth.newFindings)

        // App 列表这次没读到: 提示保持原样，没有新出现的。
        now += HOUR
        packages.result = Reading.Unavailable(Reading.Reason.FAILED)
        usageUpTo()
        assertEquals(emptyList<Finding>(), refresh().newFindings)

        // 使用情况读不到: 不知道中间有没有打开过，提示消失。下次又读到了，它原样回来，算"新出现的"。
        // 所以通知那边要自己记住通知过哪些事（见 NoticeStore）。
        now += HOUR
        install(app(a, permissions = mapOf(camera to false)), sideloaded)
        usage.result = Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        assertEquals(emptyList<Finding>(), refresh().newFindings)
        assertTrue("R19" !in findingRules(a))
        now += HOUR
        usageUpTo()
        assertEquals(listOf(a to RuleId.R19), refresh().newFindings.map { it.packageName to it.rule })
    }

    @Test
    fun `独占 - 进行期间刷新不跑；有刷新在跑时等它跑完`() = runBlocking {
        val blocking = BlockingPackages(Reading.Ok(listOf(app(a))))
        val pipeline = pipeline(blocking, Dispatchers.IO)
        blocking.release.countDown()
        assertEquals(RefreshOutcome.AlreadyRunning, pipeline.exclusive { pipeline.refresh(RefreshTrigger.SCHEDULED) })
        assertEquals(0, db.feedDao().snapshotCount())
        // 做完以后刷新照常。抛了异常也一样放开。
        assertTrue(runCatching { pipeline.exclusive { error("boom") } }.isFailure)
        assertTrue(pipeline.refresh(RefreshTrigger.MANUAL) is RefreshOutcome.Done)

        val slow = BlockingPackages(Reading.Ok(listOf(app(a))))
        val second = pipeline(slow, Dispatchers.IO)
        val running = async(Dispatchers.IO) { second.refresh(RefreshTrigger.SCHEDULED) }
        check(slow.entered.await(10, TimeUnit.SECONDS))
        val waiting = async(Dispatchers.IO) { second.exclusive { db.feedDao().snapshotCount() } }
        assertNull("刷新还没跑完: 独占的事还在等", withTimeoutOrNull(200) { waiting.await() })
        slow.release.countDown()
        assertTrue(running.await() is RefreshOutcome.Done)
        assertEquals("等到的是刷新写完以后的数据库", 2, waiting.await())
    }

    /** 调用时停住，等测试放行。 */
    private class BlockingPackages(private val result: Reading<List<AppState>>) : PackageGateway {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        override fun installedApps(known: Map<String, AppRecord>): Reading<List<AppState>> {
            entered.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            return result
        }
    }

    @Test
    fun `同一时间只跑一个刷新`() = runBlocking {
        val blocking = BlockingPackages(Reading.Ok(listOf(app(a))))
        val pipeline = pipeline(blocking, Dispatchers.IO)
        val running = async(Dispatchers.IO) { pipeline.refresh(RefreshTrigger.SCHEDULED) }
        check(blocking.entered.await(10, TimeUnit.SECONDS))
        assertEquals(RefreshOutcome.AlreadyRunning, pipeline.refresh(RefreshTrigger.MANUAL))
        assertEquals(0, db.feedDao().snapshotCount())
        blocking.release.countDown()
        assertTrue(running.await() is RefreshOutcome.Done)
        assertEquals(1, db.feedDao().snapshotCount())
        // 跑完以后可以再跑。
        assertTrue(pipeline.refresh(RefreshTrigger.MANUAL) is RefreshOutcome.Done)
        assertEquals(2 to "manual", db.feedDao().snapshotCount() to db.feedDao().latestSnapshot()!!.trigger)
    }

    @Test
    fun `刷新被取消时数据库一个字都不改，之后还能再刷新`() = runBlocking {
        val blocking = BlockingPackages(Reading.Ok(listOf(app(a))))
        val pipeline = pipeline(blocking, Dispatchers.IO)
        val job = launch(Dispatchers.IO) { check(pipeline.refresh(RefreshTrigger.MANUAL) is RefreshOutcome.Done) }
        check(blocking.entered.await(10, TimeUnit.SECONDS))
        val before = totalChanges()
        job.cancel()
        blocking.release.countDown()
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(0, totalChanges() - before)
        assertEquals(0, db.feedDao().snapshotCount())
        assertEquals(0, db.stateDao().apps().size)
        assertNotNull((pipeline.refresh(RefreshTrigger.MANUAL) as RefreshOutcome.Done).result)
        assertEquals(1, db.stateDao().apps().size)
    }
}
