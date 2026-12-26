package io.github.handsomevictor.accessmonitor.ui.apps

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.GrantMonitor
import io.github.handsomevictor.accessmonitor.Refresher
import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.list.AppFilter
import io.github.handsomevictor.accessmonitor.core.list.AppKind
import io.github.handsomevictor.accessmonitor.core.list.AppSort
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 应用页的状态: 数据来自数据库，筛选、排序、搜索、读不到的说明。用假网关和内存里的数据库测。 */
@RunWith(AndroidJUnit4::class)
class AppsViewModelTest {

    private val hour = 3_600_000L
    private val day = 24 * hour
    private val now = 20_000 * day + 10 * hour
    private val packages = FakePackageGateway()
    private val special = FakeSpecialAccessGateway()
    private val appOps = FakeAppOpsGateway()
    private val net = FakeNetStatsGateway()
    private val usage = FakeUsageGateway()
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private lateinit var db: InMemoryDatabase
    private lateinit var repository: MonitorRepository
    private lateinit var viewModel: AppsViewModel
    private lateinit var grantMonitor: GrantMonitor
    private var grants = Grants(appOpsStats = true, usageAccess = true, notifications = false)

    private val maps = "com.example.maps"
    private val chat = "com.example.chat"
    private val service = "com.example.service"

    @Before
    fun open() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = InMemoryDatabase(context)
        // 规则换成固定的: 聊天有一条"高"，地图有一条"低"。这里测的是页面，不是规则。
        val rules = { facts: io.github.handsomevictor.accessmonitor.core.rules.AppFacts ->
            when (facts.state.packageName) {
                chat -> listOf(Finding(chat, RuleId.R01, Severity.HIGH, listOf(Evidence.KnownCollector("x", "basis"))))
                maps -> listOf(Finding(maps, RuleId.R15, Severity.LOW, listOf(Evidence.KnownCollector("y", "basis"))))
                else -> emptyList()
            }
        }
        val pipeline = RefreshPipeline(db.database, packages, special, appOps, net, usage, rules = rules, clock = { now })
        repository = MonitorRepository(db.database, pipeline, FakeComponentGateway(), clock = { now })
        val refresher = Refresher(repository, scope)
        grantMonitor = GrantMonitor(scope = scope, read = { grants }, onGained = {}, dispatcher = Dispatchers.Main)
        viewModel = AppsViewModel(repository, refresher, grantMonitor, clock = { now }, started = SharingStarted.Eagerly)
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

    private fun app(name: String, uid: Int, label: String, system: Boolean = false, launcher: Boolean = true, installed: Long = now - 30 * day, granted: List<String> = emptyList()) = AppState(
        AppRecord(name, uid, label, 1, "1", isSystem = system, hasLauncher = launcher, installer = null, signingSha256 = setOf("aa11"), targetSdk = 35, firstInstall = installed, lastUpdate = installed),
        granted.associateWith { PermissionState(true, Protection.DANGEROUS) },
    )

    private fun seed() {
        packages.result = Reading.Ok(
            listOf(
                app(maps, 10_001, "Maps", granted = listOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.CAMERA"), installed = now - 2 * day),
                app(chat, 10_002, "chat", granted = listOf("android.permission.RECORD_AUDIO")),
                app(service, 10_003, "", system = true, launcher = false, installed = now - 900 * day),
            ),
        )
        appOps.result = Reading.Ok(mapOf(maps to mapOf(OpCatalog.FINE_LOCATION to OpAccess(OpMode.ALLOWED, lastAccessBackground = now - hour))))
        net.result = Reading.Ok(listOf(NetUsage(10_003, now - 5 * hour, now - 4 * hour, NetworkType.WIFI, txBackground = 7_000_000)))
        runBlocking { repository.refresh(RefreshTrigger.MANUAL) }
    }

    /** 数据库的查询和筛选都在后台线程上，结果回到主线程: 等到 [done] 成立为止。 */
    private fun await(what: String, done: (AppsUiState) -> Boolean): AppsUiState {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            val state = viewModel.state.value
            if (done(state)) return state
            Thread.sleep(10)
        }
        throw AssertionError("等不到: $what。现在是 ${viewModel.state.value}")
    }

    /**
     * 等 [seed] 灌的东西全部到齐: 三个应用，加上权限、提示、访问记录和流量。
     *
     * 这些在不同的表里，各自通知界面。只等"三个应用"的话，可能拿到别的还没到的那一版
     * （整套测试连跑时会遇到: 有时是访问记录没到，有时是权限没到）。
     */
    private fun awaitSeeded(): AppsUiState = await("三个应用，带着权限、提示、访问记录和流量") { state ->
        state.total == 3 &&
            state.rows.any { it.granted.isNotEmpty() } &&
            state.rows.any { it.severity != null } &&
            state.rows.any { it.latestAccess != null } &&
            state.rows.any { it.backgroundBytes != null }
    }

    private fun names(state: AppsUiState) = state.rows.map { it.packageName }

    @Test
    fun `一开始是加载中；数据库是空的时候是 0 个应用，不是报错`() {
        assertTrue(AppsUiState().loading)
        val state = await("第一批结果") { !it.loading }
        assertEquals(0 to emptyList<AppRowUi>(), state.total to state.rows)
        assertEquals(emptyList<UnreadableUi>(), state.unreadable)
    }

    @Test
    fun `默认按提示严重程度排；每一行带着名称、权限类别、流量、最近访问`() {
        seed()
        val state = awaitSeeded()
        assertEquals(listOf(chat, maps, service), names(state))
        assertEquals(AppSort.SEVERITY, state.sort)
        val row = state.rows[1]
        assertEquals("Maps" to Severity.LOW, row.name to row.severity)
        assertEquals(listOf(DataCategory.LOCATION, DataCategory.CAMERA), row.granted)
        assertEquals(now - hour, row.latestAccess)
        val last = state.rows[2]
        assertEquals("没有名称的用包名", service, last.name)
        assertEquals(7_000_000L to null, last.backgroundBytes to last.severity)
        assertEquals(now, state.now)
    }

    @Test
    fun `搜索 - 输入框里的字立刻更新，列表跟着变；清掉以后全部回来`() {
        seed()
        awaitSeeded()
        viewModel.onQuery("MAP")
        assertEquals("MAP", viewModel.query)
        val found = await("搜索结果") { it.filter.query == "MAP" }
        assertEquals(listOf(maps), names(found))
        assertEquals("总数不受筛选影响", 3, found.total)
        viewModel.clearFilters()
        assertEquals("", viewModel.query)
        assertEquals(3, await("全部回来") { it.filter == AppFilter() }.rows.size)
    }

    @Test
    fun `筛选 - 每个标签都能开能关`() {
        seed()
        awaitSeeded()
        viewModel.toggleKind(AppKind.SYSTEM)
        assertEquals(listOf(service), names(await("系统应用") { it.filter.kinds == setOf(AppKind.SYSTEM) }))
        viewModel.toggleKind(AppKind.SYSTEM)
        viewModel.toggleWithFindings()
        assertEquals(listOf(chat, maps), names(await("有提示") { it.filter == AppFilter(withFindings = true) }))
        viewModel.toggleWithFindings()
        viewModel.toggleNoLauncher()
        assertEquals(listOf(service), names(await("无桌面图标") { it.filter == AppFilter(noLauncher = true) }))
        viewModel.toggleNoLauncher()
        viewModel.toggleGranted(DataCategory.MICROPHONE)
        assertEquals(listOf(chat), names(await("有麦克风权限") { it.filter == AppFilter(granted = setOf(DataCategory.MICROPHONE)) }))
        viewModel.toggleGranted(DataCategory.MICROPHONE)
        viewModel.toggleAccessed(DataCategory.LOCATION)
        assertEquals(listOf(maps), names(await("最近访问过位置") { it.filter == AppFilter(accessed = setOf(DataCategory.LOCATION)) }))
        viewModel.toggleAccessed(DataCategory.LOCATION)
        assertEquals(3, await("全部关掉") { it.filter == AppFilter() }.rows.size)
    }

    @Test
    fun `排序 - 换一种排法顺序就变`() {
        seed()
        awaitSeeded()
        viewModel.sortBy(AppSort.NAME)
        assertEquals(listOf(chat, service, maps), names(await("按名称") { it.sort == AppSort.NAME }))
        viewModel.sortBy(AppSort.BACKGROUND_TRAFFIC)
        assertEquals(service, names(await("按后台流量") { it.sort == AppSort.BACKGROUND_TRAFFIC }).first())
        viewModel.sortBy(AppSort.LAST_ACCESS)
        assertEquals(maps, names(await("按最近访问") { it.sort == AppSort.LAST_ACCESS }).first())
        viewModel.sortBy(AppSort.INSTALLED)
        assertEquals(listOf(maps, chat, service), names(await("按安装时间") { it.sort == AppSort.INSTALLED }))
    }

    @Test
    fun `读不到的数据要说出来，带着原因；读到了就不说`() {
        packages.result = Reading.Ok(listOf(app(maps, 10_001, "Maps")))
        appOps.result = Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        net.result = Reading.Unavailable(Reading.Reason.FAILED, "SecurityException")
        runBlocking { repository.refresh(RefreshTrigger.MANUAL) }
        // "读不到"来自另一张表，比应用列表晚到: 等它也到了再比。
        val state = await("一个应用，读不到的两项") { it.total == 1 && it.unreadable.size == 2 }
        assertEquals(
            listOf(UnreadableUi(UnreadableKind.ACCESS, Reading.Reason.NOT_GRANTED), UnreadableUi(UnreadableKind.TRAFFIC, Reading.Reason.FAILED)),
            state.unreadable,
        )
        assertEquals("读不到流量时是空的，不是 0", null, state.rows.single().backgroundBytes)

        appOps.result = Reading.Ok(emptyMap())
        net.result = Reading.Ok(emptyList())
        viewModel.refresh()
        assertEquals(emptyList<UnreadableUi>(), await("读到了") { it.unreadable.isEmpty() && !it.refreshing }.unreadable)
    }

    @Test
    fun `手动刷新 - 新装的应用出现在列表里`() {
        seed()
        awaitSeeded()
        val calls = packages.calls
        packages.result = Reading.Ok(listOf(app("com.example.fresh", 10_009, "Fresh")))
        viewModel.refresh()
        val state = await("刷新以后") { it.total == 1 && !it.refreshing }
        assertEquals(listOf("com.example.fresh"), names(state))
        assertEquals(calls + 1, packages.calls)
        assertEquals(false, state.refreshFailed)
    }

    private fun checkGrants() {
        grantMonitor.check()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `授权状态还没看过 - 不显示横幅；看过、都有 - 也不显示`() {
        seed()
        assertNull(awaitSeeded().missingGrants)
        checkGrants()
        assertNull(awaitSeeded().missingGrants)
    }

    @Test
    fun `缺授权 - 横幅写缺哪几项；授权补上以后横幅自己消失`() {
        seed()
        grants = Grants(appOpsStats = false, usageAccess = true, notifications = false)
        checkGrants()
        assertEquals(MissingGrants(usageAccess = false, accessRecords = true), await("有横幅") { it.missingGrants != null }.missingGrants)
        grants = grants.copy(usageAccess = false)
        checkGrants()
        assertEquals(MissingGrants(usageAccess = true, accessRecords = true), await("两项") { it.missingGrants?.usageAccess == true }.missingGrants)
        grants = Grants(appOpsStats = true, usageAccess = true, notifications = false)
        checkGrants()
        assertNull(await("没有横幅") { it.missingGrants == null }.missingGrants)
    }

    @Test
    fun `关掉横幅以后不再出现，哪怕授权状态又变了`() {
        seed()
        grants = Grants(appOpsStats = false, usageAccess = false, notifications = false)
        checkGrants()
        val _ = await("有横幅") { it.missingGrants != null }
        viewModel.dismissBanner()
        assertNull(await("关掉了") { it.missingGrants == null }.missingGrants)
        grants = grants.copy(usageAccess = true)
        checkGrants()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(await("还是没有") { it.total == 3 }.missingGrants)
        assertEquals(true, grantMonitor.bannerDismissed.value)
    }
}
