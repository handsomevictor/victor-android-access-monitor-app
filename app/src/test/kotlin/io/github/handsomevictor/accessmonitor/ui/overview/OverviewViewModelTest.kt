package io.github.handsomevictor.accessmonitor.ui.overview

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.GrantMonitor
import io.github.handsomevictor.accessmonitor.Refresher
import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.feed.FeedChange
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.overview.TrafficRange
import io.github.handsomevictor.accessmonitor.core.rules.AppFacts
import io.github.handsomevictor.accessmonitor.data.db.InMemoryDatabase
import io.github.handsomevictor.accessmonitor.data.gateway.FakeAppOpsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeComponentGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeNetStatsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakePackageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeSpecialAccessGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeUsageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshPipeline
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshTrigger
import io.github.handsomevictor.accessmonitor.data.repo.MonitorRepository
import io.github.handsomevictor.accessmonitor.stopAndWait
import io.github.handsomevictor.accessmonitor.ui.onboarding.MissingGrants
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 总览页的状态: 四张卡片各自的几种情况、换时间范围、展开全部。用假网关和内存里的数据库测。 */
@RunWith(AndroidJUnit4::class)
class OverviewViewModelTest {

    private val hour = 3_600_000L
    private val day = 24 * hour
    private val today = 20_000L
    private var now = today * day + 10 * hour
    private val packages = FakePackageGateway()
    private val special = FakeSpecialAccessGateway()
    private val appOps = FakeAppOpsGateway()
    private val net = FakeNetStatsGateway()
    private val usage = FakeUsageGateway()
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private lateinit var db: InMemoryDatabase
    private lateinit var repository: MonitorRepository
    private lateinit var viewModel: OverviewViewModel
    private lateinit var grantMonitor: GrantMonitor
    private var grants = Grants(appOpsStats = true, usageAccess = true, notifications = false)
    private var zone: ZoneId = ZoneOffset.UTC

    /** 规则换成固定的: 每个包名要报哪几条。这里测的是页面，不是规则。 */
    private var findings: Map<String, List<Pair<RuleId, Severity>>> = emptyMap()

    private val maps = "com.example.maps"
    private val chat = "com.example.chat"
    private val notes = "com.example.notes"
    private val service = "com.example.service"
    private val helper = "com.example.helper"

    @Before
    fun open() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = InMemoryDatabase(context)
        val rules = { facts: AppFacts ->
            findings[facts.state.packageName].orEmpty().map { (rule, severity) ->
                Finding(facts.state.packageName, rule, severity, listOf(Evidence.KnownCollector("x", "basis")))
            }
        }
        val pipeline = RefreshPipeline(db.database, packages, special, appOps, net, usage, rules = rules, clock = { now })
        repository = MonitorRepository(db.database, pipeline, FakeComponentGateway(), clock = { now })
        val refresher = Refresher(repository, scope)
        grantMonitor = GrantMonitor(scope = scope, read = { grants }, onGained = {}, dispatcher = Dispatchers.Main)
        viewModel = OverviewViewModel(repository, refresher, grantMonitor, clock = { now }, zone = { zone }, started = SharingStarted.Eagerly)
        // 页面在的时候一直有人订阅；这里模拟它。
        scope.launch(Dispatchers.Main) { viewModel.state.collect { } }
    }

    @After
    fun close() {
        // 先等协程都停了再关数据库，见 stopAndWait 的说明。
        viewModel.stopAndWait()
        scope.stopAndWait()
        db.close()
    }

    private fun app(name: String, uid: Int, label: String) = AppState(
        AppRecord(name, uid, label, 1, "1", isSystem = false, hasLauncher = true, installer = null, signingSha256 = setOf("aa11"), targetSdk = 35, firstInstall = 1, lastUpdate = 1),
        emptyMap(),
    )

    private fun bucket(uid: Int, daysAgo: Int, background: Long, foreground: Long = 0): NetUsage {
        val start = (today - daysAgo) * day
        return NetUsage(uid, start + hour, start + 3 * hour, NetworkType.WIFI, rxBackground = background, rxForeground = foreground)
    }

    private fun refresh() = runBlocking { val _ = repository.refresh(RefreshTrigger.MANUAL) }

    /**
     * 四个应用，其中聊天和它的助手共用一个编号。
     * - 提示: 聊天两条（高、中），地图一条（低），笔记一条（中）。
     * - 最近访问: 地图 1 小时前用了位置，聊天 2 小时前用了位置和麦克风，笔记 3 天前用了相机。
     * - 流量: 今天地图后台 7 MB（前台 1 MB）；3 天前聊天那个编号后台 5 MB（前台 15 MB）；10 天前笔记后台 9 MB。
     */
    private fun seed() {
        packages.result = Reading.Ok(
            listOf(app(maps, 10_001, "Maps"), app(chat, 10_002, "chat"), app(helper, 10_002, "Chat Helper"), app(notes, 10_003, "Notes"), app(service, 10_004, "")),
        )
        findings = mapOf(
            chat to listOf(RuleId.R01 to Severity.HIGH, RuleId.R05 to Severity.MEDIUM),
            maps to listOf(RuleId.R15 to Severity.LOW),
            notes to listOf(RuleId.R13 to Severity.MEDIUM),
        )
        appOps.result = Reading.Ok(
            mapOf(
                maps to mapOf(OpCatalog.FINE_LOCATION to OpAccess(OpMode.ALLOWED, lastAccessBackground = now - hour)),
                chat to mapOf(
                    OpCatalog.COARSE_LOCATION to OpAccess(OpMode.ALLOWED, lastAccessForeground = now - 2 * hour),
                    OpCatalog.RECORD_AUDIO to OpAccess(OpMode.ALLOWED, lastAccessForeground = now - 2 * hour),
                ),
                notes to mapOf(OpCatalog.CAMERA to OpAccess(OpMode.ALLOWED, lastAccessForeground = now - 3 * day)),
            ),
        )
        net.result = Reading.Ok(
            listOf(
                bucket(10_001, daysAgo = 0, background = 7_000_000, foreground = 1_000_000),
                bucket(10_002, daysAgo = 3, background = 5_000_000, foreground = 15_000_000),
                bucket(10_003, daysAgo = 10, background = 9_000_000),
            ),
        )
        refresh()
    }

    /** 数据库的查询和整理都在后台线程上，结果回到主线程: 等到 [done] 成立为止。 */
    private fun await(what: String, done: (OverviewUiState) -> Boolean): OverviewUiState {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            val state = viewModel.state.value
            if (done(state)) return state
            Thread.sleep(10)
        }
        throw AssertionError("等不到: $what。现在是 ${viewModel.state.value}")
    }

    /** 等 [seed] 灌的东西全部到齐（它们在不同的表里，各自通知界面）。 */
    private fun awaitSeeded(): OverviewUiState = await("五个应用，带着提示、访问记录和流量") { state ->
        state.appCount == 5 && state.alertCount == 3 && state.noted.size == 1 && state.access.isNotEmpty() && state.traffic.size == 2 && state.accessUnreadable == null
    }

    private fun checkGrants() {
        grantMonitor.check()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `一开始是加载中；从来没检查过时说没检查过，不给任何结论`() {
        assertTrue(OverviewUiState().loading)
        val state = await("第一批结果") { !it.loading }
        assertFalse(state.everRefreshed)
        assertNull(state.lastRefresh)
        assertEquals(0, state.appCount)
        assertEquals(emptyList<AlertRowUi>(), state.alerts)
        assertEquals(emptyList<AccessRowUi>(), state.access)
        assertEquals(emptyList<TrafficRowUi>(), state.traffic)
        assertEquals(emptyList<ChangeRowUi>(), state.changes)
        // 没检查过，访问记录和流量都算"不知道"，不是"没有"。
        assertEquals(Reading.Reason.FAILED to Reading.Reason.FAILED, state.accessUnreadable to state.trafficUnreadable)
    }

    @Test
    fun `检查过以后 - 监控的应用数、上次检查的时间、是哪一天`() {
        seed()
        val state = awaitSeeded()
        assertTrue(state.everRefreshed)
        assertEquals(5, state.appCount)
        assertEquals(now to today, state.lastRefresh to state.lastRefreshDay)
        assertEquals(today, state.today)
        assertNull(state.appsUnreadable)
        assertFalse(state.alertsPartial)
    }

    @Test
    fun `今天和上次检查是哪一天，按手机的时区算`() {
        zone = ZoneId.of("Asia/Tokyo")
        seed()
        // UTC 的 10 点是东京的 19 点，还是同一天；再过 6 小时东京已经是第二天了。
        assertEquals(today to today, awaitSeeded().let { it.today to it.lastRefreshDay })
        now += 6 * hour
        refresh()
        val later = await("第二次检查") { it.lastRefresh == now }
        assertEquals(today + 1 to today + 1, later.today to later.lastRefreshDay)
    }

    @Test
    fun `需要关注 - 只有高和中的，严重的在前，一样严重的按名称；每条带着应用的名称；低的另成一组`() {
        seed()
        val state = awaitSeeded()
        assertEquals(
            listOf(
                AlertRowUi(chat, "chat", 1, RuleId.R01, Severity.HIGH),
                AlertRowUi(chat, "chat", 1, RuleId.R05, Severity.MEDIUM),
                AlertRowUi(notes, "Notes", 1, RuleId.R13, Severity.MEDIUM),
            ),
            state.alerts,
        )
        assertEquals(3, state.alertCount)
        assertFalse(state.alertsExpanded)
        assertEquals(listOf(AlertRowUi(maps, "Maps", 1, RuleId.R15, Severity.LOW)), state.noted)
        assertFalse(state.notedExpanded)
    }

    @Test
    fun `其他（知道就行）- 低和信息的都在这一组，低的在前；默认收着，点了展开，再点收回去；和上面那组各管各的`() {
        seed()
        findings = findings + mapOf(service to listOf(RuleId.R17 to Severity.INFO))
        now += hour
        refresh()
        val state = await("两条知道就行的") { it.noted.size == 2 }
        assertEquals(listOf(RuleId.R15 to Severity.LOW, RuleId.R17 to Severity.INFO), state.noted.map { it.rule to it.severity })
        assertEquals(3, state.alertCount)
        assertFalse(state.notedExpanded)

        viewModel.toggleNoted()
        val open = await("展开") { it.notedExpanded }
        assertFalse(open.alertsExpanded)
        assertEquals(state.noted, open.noted)
        viewModel.toggleNoted()
        val _ = await("收起") { !it.notedExpanded }
    }

    @Test
    fun `只有低和信息的提示时 - 需要关注是空的，那一组里有`() {
        packages.result = Reading.Ok(listOf(app(maps, 10_001, "Maps")))
        findings = mapOf(maps to listOf(RuleId.R15 to Severity.LOW))
        appOps.result = Reading.Ok(emptyMap())
        net.result = Reading.Ok(emptyList())
        refresh()
        val state = await("一条低的") { it.noted.size == 1 }
        assertEquals(0 to emptyList<AlertRowUi>(), state.alertCount to state.alerts)
        assertFalse(state.alertsPartial)
    }

    @Test
    fun `需要关注 - 用户标了信任的不算；取消信任以后回来`() {
        seed()
        val _ = awaitSeeded()
        runBlocking { repository.setTrusted(chat, RuleId.R01, true) }
        val trusted = await("少一条") { it.alertCount == 2 }
        assertEquals(listOf(RuleId.R05, RuleId.R13), trusted.alerts.map { it.rule })
        runBlocking { repository.setTrusted(chat, RuleId.R01, false) }
        assertEquals(RuleId.R01, await("回来了") { it.alertCount == 3 }.alerts.first().rule)
        // 低的那一条标了信任，也从它那一组里拿掉。
        runBlocking { repository.setTrusted(maps, RuleId.R15, true) }
        assertEquals(emptyList<AlertRowUi>(), await("那一组空了") { it.noted.isEmpty() }.noted)
    }

    @Test
    fun `需要关注 - 多于 5 条时先显示 5 条；展开以后全部；再点收回去`() {
        seed()
        // 原来高和中的有三条，再加四条，一共七条；另有两条低和信息的，不算在里面。
        findings = findings + mapOf(
            service to listOf(RuleId.R02 to Severity.HIGH, RuleId.R06 to Severity.MEDIUM, RuleId.R09 to Severity.MEDIUM, RuleId.R14 to Severity.MEDIUM, RuleId.R17 to Severity.INFO),
        )
        now += hour
        refresh()
        val collapsed = await("七条") { it.alertCount == 7 }
        assertEquals(5, collapsed.alerts.size)
        assertFalse(collapsed.alertsExpanded)
        assertEquals(listOf(Severity.HIGH, Severity.HIGH, Severity.MEDIUM, Severity.MEDIUM, Severity.MEDIUM), collapsed.alerts.map { it.severity })
        // 没有名称的应用用包名。
        assertEquals(service, collapsed.alerts.first { it.packageName == service }.appName)

        viewModel.toggleAlerts()
        val expanded = await("展开") { it.alertsExpanded }
        assertEquals(7 to 7, expanded.alerts.size to expanded.alertCount)
        assertEquals(Severity.MEDIUM, expanded.alerts.last().severity)
        assertEquals(listOf(Severity.LOW, Severity.INFO), expanded.noted.map { it.severity })
        assertEquals(collapsed.alerts, expanded.alerts.take(5))

        viewModel.toggleAlerts()
        assertEquals(5, await("收起") { !it.alertsExpanded }.alerts.size)
    }

    @Test
    fun `需要关注 - 正好 5 条时全显示`() {
        seed()
        findings = findings + mapOf(service to listOf(RuleId.R02 to Severity.HIGH, RuleId.R06 to Severity.MEDIUM, RuleId.R17 to Severity.INFO))
        now += hour
        refresh()
        val state = await("五条") { it.alertCount == 5 }
        assertEquals(5, state.alerts.size)
        assertEquals(2, state.noted.size)
    }

    @Test
    fun `需要关注 - 没有提示时是空的，并且知道是不是都读到了`() {
        packages.result = Reading.Ok(listOf(app(maps, 10_001, "Maps")))
        appOps.result = Reading.Ok(emptyMap())
        net.result = Reading.Ok(emptyList())
        refresh()
        val clear = await("检查过") { it.everRefreshed && it.appCount == 1 && it.accessUnreadable == null && it.trafficUnreadable == null }
        assertEquals(0 to emptyList<AlertRowUi>(), clear.alertCount to clear.alerts)
        assertFalse(clear.alertsPartial)

        appOps.result = Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        now += hour
        refresh()
        assertTrue(await("访问记录读不到了") { it.accessUnreadable != null }.alertsPartial)
    }

    @Test
    fun `敏感访问 - 每类数据数的是最近 24 小时访问过的应用个数，更早的不算`() {
        seed()
        val state = awaitSeeded()
        assertEquals(listOf(AccessRowUi(DataCategory.LOCATION, 2), AccessRowUi(DataCategory.MICROPHONE, 1)), state.access)
        assertNull(state.accessUnreadable)
    }

    @Test
    fun `敏感访问 - 读得到、没有应用访问过时是空的，不带原因`() {
        packages.result = Reading.Ok(listOf(app(maps, 10_001, "Maps")))
        appOps.result = Reading.Ok(emptyMap())
        refresh()
        val state = await("检查过") { it.everRefreshed && it.appCount == 1 && it.accessUnreadable == null }
        assertEquals(emptyList<AccessRowUi>(), state.access)
    }

    @Test
    fun `敏感访问 - 没授权时带着原因，不拿上一次读到的当成最近 24 小时`() {
        seed()
        val _ = awaitSeeded()
        appOps.result = Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        now += hour
        refresh()
        val state = await("读不到了") { it.accessUnreadable != null }
        assertEquals(Reading.Reason.NOT_GRANTED, state.accessUnreadable)
        assertEquals(emptyList<AccessRowUi>(), state.access)
        // 别的卡片不受影响。
        assertEquals(2, state.traffic.size)
        assertNull(state.trafficUnreadable)
    }

    @Test
    fun `敏感访问 - 因为别的原因读不到时带着那个原因`() {
        packages.result = Reading.Ok(listOf(app(maps, 10_001, "Maps")))
        appOps.failure = IllegalStateException("boom")
        net.result = Reading.Unavailable(Reading.Reason.UNSUPPORTED)
        refresh()
        val state = await("检查过") { it.everRefreshed && it.appCount == 1 }
        assertEquals(Reading.Reason.FAILED to Reading.Reason.UNSUPPORTED, state.accessUnreadable to state.trafficUnreadable)
        assertEquals(emptyList<AccessRowUi>() to emptyList<TrafficRowUi>(), state.access to state.traffic)
    }

    @Test
    fun `后台流量 - 默认 7 天，多的在前；共用编号的合成一行；带着占比和从什么时候算起`() {
        seed()
        val state = awaitSeeded()
        assertEquals(TrafficRange.WEEK, state.range)
        assertEquals(
            listOf(
                TrafficRowUi(maps, "Maps", 1, others = 0, background = 7_000_000, percent = 88, bar = 1f),
                // 聊天和它的助手记在一起: 写名称排在前面的那个，另外还有一个。
                // 横条是和第一名比（500 万 ÷ 700 万），不是它自己的后台占比（25%）。
                TrafficRowUi(chat, "chat", 1, others = 1, background = 5_000_000, percent = 25, bar = 5f / 7f),
            ),
            state.traffic,
        )
        assertEquals((today - 6) * day, state.trafficSince)
        // 记录从 10 天前就有，盖得住 7 天。
        assertNull(state.trafficRecordedSince)
        assertEquals(MonitorRepository.trafficWindowStart(now), state.trafficSince)
    }

    @Test
    fun `后台流量 - 换成 24 小时只算昨天和今天；换成 30 天全算上，并说明记录从哪天才开始`() {
        seed()
        val _ = awaitSeeded()
        viewModel.selectRange(TrafficRange.DAY)
        val oneDay = await("24 小时") { it.range == TrafficRange.DAY }
        assertEquals(listOf(maps), oneDay.traffic.map { it.packageName })
        assertEquals((today - 1) * day, oneDay.trafficSince)
        assertNull(oneDay.trafficRecordedSince)

        viewModel.selectRange(TrafficRange.MONTH)
        val month = await("30 天") { it.range == TrafficRange.MONTH }
        assertEquals(listOf(notes, maps, chat), month.traffic.map { it.packageName })
        assertEquals(listOf(100, 88, 25), month.traffic.map { it.percent })
        // 换了范围，第一名换了人，横条跟着重新比: 第一名总是满的。
        assertEquals(1f, month.traffic.first().bar)
        assertTrue(month.traffic.zipWithNext().all { (a, b) -> a.bar >= b.bar })
        assertEquals((today - 29) * day, month.trafficSince)
        assertEquals((today - 10) * day, month.trafficRecordedSince)

        viewModel.selectRange(TrafficRange.WEEK)
        assertEquals(listOf(maps, chat), await("7 天") { it.range == TrafficRange.WEEK }.traffic.map { it.packageName })
    }

    @Test
    fun `后台流量 - 最多 5 行`() {
        val names = (1..7).map { "com.example.app$it" }
        packages.result = Reading.Ok(names.mapIndexed { index, name -> app(name, 10_010 + index, "App ${index + 1}") })
        appOps.result = Reading.Ok(emptyMap())
        net.result = Reading.Ok(names.indices.map { bucket(10_010 + it, daysAgo = 1, background = 1_000_000L * (it + 1)) })
        refresh()
        val state = await("有流量") { it.traffic.isNotEmpty() && it.appCount == 7 }
        assertEquals(names.reversed().take(5), state.traffic.map { it.packageName })
    }

    @Test
    fun `后台流量 - 读得到、没有后台流量时是空的，不带原因`() {
        packages.result = Reading.Ok(listOf(app(maps, 10_001, "Maps")))
        net.result = Reading.Ok(listOf(bucket(10_001, daysAgo = 0, background = 0, foreground = 4_000_000)))
        refresh()
        val state = await("检查过") { it.everRefreshed && it.appCount == 1 && it.trafficUnreadable == null }
        assertEquals(emptyList<TrafficRowUi>(), state.traffic)
    }

    @Test
    fun `后台流量 - 没授权时带着原因，不显示上一次读到的`() {
        seed()
        val _ = awaitSeeded()
        net.result = Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        now += hour
        refresh()
        val state = await("读不到了") { it.trafficUnreadable != null }
        assertEquals(Reading.Reason.NOT_GRANTED, state.trafficUnreadable)
        assertEquals(emptyList<TrafficRowUi>(), state.traffic)
        assertTrue(state.alertsPartial)
        // 别的卡片不受影响。
        assertEquals(2, state.access.size)
    }

    @Test
    fun `最近变化 - 第一次检查没有变化；之后装了、卸了都记下，新的在前，最多 5 条`() {
        seed()
        assertEquals(emptyList<ChangeRowUi>(), awaitSeeded().changes)

        val before = (packages.result as Reading.Ok).value
        now += hour
        packages.result = Reading.Ok(before + app("com.example.new", 10_020, "New"))
        refresh()
        val installed = await("装了一个") { it.changes.size == 1 }.changes.single()
        assertEquals("New" to today, installed.row.appName to installed.day)
        assertTrue(installed.row.change is FeedChange.Installed)
        assertTrue(installed.row.installed)

        // 第二天一下卸了五个: 加上前一天装的那条一共六条，只显示最新的五条，已经卸载的名称从记录里找。
        now += day
        packages.result = Reading.Ok(listOf(app(maps, 10_001, "Maps")))
        refresh()
        val state = await("又卸了") { it.changes.size == 5 && it.appCount == 1 }
        assertTrue(state.changes.all { it.row.change == FeedChange.Removed && it.day == today + 1 && !it.row.installed })
        assertTrue(state.changes.any { it.row.appName == "Notes" })
        assertEquals(today + 1, state.today)
    }

    @Test
    fun `读不到应用列表时带着原因`() {
        packages.result = Reading.Unavailable(Reading.Reason.FAILED)
        refresh()
        val state = await("检查过") { it.everRefreshed }
        assertEquals(Reading.Reason.FAILED, state.appsUnreadable)
        assertEquals(0, state.appCount)
        // 一次都没读成过: 没有"上次检查"。
        assertNull(state.appsLastOk)
    }

    @Test
    fun `这次没读到应用列表 - 带着上一次读成的时间，上次读到的内容还在`() {
        seed()
        val _ = awaitSeeded()
        val lastOk = now
        packages.result = Reading.Unavailable(Reading.Reason.FAILED)
        now += 2 * hour
        refresh()
        val state = await("这次没读到") { it.appsUnreadable != null }
        assertEquals(Reading.Reason.FAILED, state.appsUnreadable)
        assertEquals(lastOk, state.appsLastOk)
        assertEquals(5, state.appCount)
        assertEquals(3, state.alertCount)
    }

    @Test
    fun `缺授权 - 还没看过授权状态时不说缺；看过以后写缺哪几项；补上以后没有了`() {
        seed()
        assertNull(awaitSeeded().missingGrants)
        grants = Grants(appOpsStats = false, usageAccess = true, notifications = false)
        checkGrants()
        assertEquals(MissingGrants(usageAccess = false, accessRecords = true), await("缺一项") { it.missingGrants != null }.missingGrants)
        grants = grants.copy(usageAccess = false)
        checkGrants()
        assertEquals(MissingGrants(usageAccess = true, accessRecords = true), await("缺两项") { it.missingGrants?.usageAccess == true }.missingGrants)
        grants = Grants(appOpsStats = true, usageAccess = true, notifications = false)
        checkGrants()
        assertNull(await("不缺了") { it.missingGrants == null }.missingGrants)
    }

    @Test
    fun `下拉刷新 - 去读一次；读完以后内容是新的`() {
        seed()
        val _ = awaitSeeded()
        val calls = packages.calls
        now += hour
        packages.result = Reading.Ok(listOf(app("com.example.fresh", 10_030, "Fresh")))
        viewModel.refresh()
        val state = await("刷新以后") { it.appCount == 1 && !it.refreshing && it.lastRefresh == now }
        assertEquals(calls + 1, packages.calls)
        assertFalse(state.refreshFailed)
    }
}
