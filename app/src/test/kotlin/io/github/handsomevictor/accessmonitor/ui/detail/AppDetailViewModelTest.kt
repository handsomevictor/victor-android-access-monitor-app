package io.github.handsomevictor.accessmonitor.ui.detail

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.capture.AppConnections
import io.github.handsomevictor.accessmonitor.core.net.CaptureScope
import io.github.handsomevictor.accessmonitor.core.net.FlowProtocol
import io.github.handsomevictor.accessmonitor.core.net.HostSource
import io.github.handsomevictor.accessmonitor.core.net.IpAddress
import io.github.handsomevictor.accessmonitor.core.net.MergedFlow
import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.model.AppComponents
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.model.UsageDay
import io.github.handsomevictor.accessmonitor.core.rules.AppFacts
import io.github.handsomevictor.accessmonitor.data.db.InMemoryDatabase
import io.github.handsomevictor.accessmonitor.data.gateway.FakeAppOpsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeComponentGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeNetStatsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakePackageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeSpecialAccessGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeUsageGateway
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshPipeline
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshTrigger
import io.github.handsomevictor.accessmonitor.data.repo.CaptureRepository
import io.github.handsomevictor.accessmonitor.data.repo.MonitorRepository
import io.github.handsomevictor.accessmonitor.stopAndWait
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

/** 详情页的状态: 数据来自数据库；组件现读；换 App 时不串。用假网关和内存里的数据库测。 */
@RunWith(AndroidJUnit4::class)
class AppDetailViewModelTest {

    private val hour = 3_600_000L
    private val day = 24 * hour
    private val now = 20_000 * day + 10 * hour
    private val p = "android.permission."
    private val packages = FakePackageGateway()
    private val special = FakeSpecialAccessGateway()
    private val appOps = FakeAppOpsGateway()
    private val net = FakeNetStatsGateway()
    private val usage = FakeUsageGateway()
    private val components = FakeComponentGateway()
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private lateinit var db: InMemoryDatabase
    private lateinit var repository: MonitorRepository
    private lateinit var captures: CaptureRepository
    private lateinit var viewModel: AppDetailViewModel

    private val chat = "com.example.chat"
    private val maps = "com.example.maps"

    @Before
    fun open() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = InMemoryDatabase(context)
        // 规则换成固定的: 聊天有三条，地图没有。这里测的是页面，不是规则。
        val rules = { facts: AppFacts ->
            if (facts.state.packageName == chat) {
                listOf(
                    Finding(chat, RuleId.R15, Severity.LOW, listOf(Evidence.GrantedPermission(p + "QUERY_ALL_PACKAGES", null))),
                    Finding(
                        chat,
                        RuleId.R19,
                        Severity.HIGH,
                        listOf(Evidence.DeniedPermission(p + "CAMERA", now - day), Evidence.Access(OpCatalog.CAMERA, now - hour, background = true)),
                    ),
                    Finding(chat, RuleId.R03, Severity.MEDIUM, listOf(Evidence.Access(OpCatalog.FINE_LOCATION, now - hour, background = true))),
                )
            } else {
                emptyList()
            }
        }
        val pipeline = RefreshPipeline(db.database, packages, special, appOps, net, usage, rules = rules, clock = { now })
        repository = MonitorRepository(db.database, pipeline, components, clock = { now })
        captures = CaptureRepository(db.database, clock = { now })
        viewModel = AppDetailViewModel(repository, captures, started = SharingStarted.Eagerly)
        scope.launch(Dispatchers.Main) { viewModel.state.collect { } }
    }

    @After
    fun close() {
        // 先等协程都停了再关数据库，见 stopAndWait 的说明。
        viewModel.stopAndWait()
        scope.stopAndWait()
        db.close()
    }

    private fun app(name: String, uid: Int, permissions: Map<String, PermissionState>) = AppState(
        AppRecord(name, uid, name.substringAfterLast('.'), 7, "1.7", isSystem = false, hasLauncher = true, installer = "com.example.store", signingSha256 = setOf("aa11"), targetSdk = 35, firstInstall = now - 30 * day, lastUpdate = now - day),
        permissions,
    )

    private val chatApp = app(
        chat,
        10_002,
        mapOf(
            p + "CAMERA" to PermissionState(false, Protection.DANGEROUS),
            p + "ACCESS_FINE_LOCATION" to PermissionState(true, Protection.DANGEROUS),
            p + "INTERNET" to PermissionState(true, Protection.NORMAL),
        ),
    )
    private val mapsApp = app(maps, 10_001, mapOf(p + "ACCESS_FINE_LOCATION" to PermissionState(true, Protection.DANGEROUS)))

    private fun seed() {
        packages.result = Reading.Ok(listOf(chatApp, mapsApp))
        special.result = mapOf(SpecialAccessType.OVERLAY to Reading.Ok(setOf(chat)))
        appOps.result = Reading.Ok(
            mapOf(chat to mapOf(OpCatalog.FINE_LOCATION to OpAccess(OpMode.FOREGROUND, lastAccessBackground = now - hour))),
        )
        refresh()
    }

    private fun refresh() {
        val _ = runBlocking { repository.refresh(RefreshTrigger.MANUAL) }
    }

    /** 数据库的查询在后台线程上，结果回到主线程: 等到 [done] 成立为止。 */
    private fun await(what: String, done: (AppDetailUiState) -> Boolean): AppDetailUiState {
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
     * 处理主线程上的消息大约 [millis] 毫秒，每毫秒看一次。
     * 按次数数，不看时钟: 测试里的系统时钟是模拟的，不随真实时间走。
     */
    private fun spinMain(millis: Int) {
        repeat(millis) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    private fun loaded(name: String) = await("$name 的详情") { it.packageName == name && !it.loading }

    @Test
    fun `还没说看哪个 App 时是加载中`() {
        val state = viewModel.state.value
        assertTrue(state.loading)
        assertNull(state.packageName)
    }

    @Test
    fun `基本信息、权限、访问记录、特殊权限都来自数据库`() {
        seed()
        viewModel.show(chat)
        val state = loaded(chat)
        assertEquals(chatApp.app, state.app)
        assertEquals(now, state.firstSeen)
        assertNull(state.removedAt)
        assertEquals(listOf(DataCategory.LOCATION, DataCategory.CAMERA), state.permissions.categories.map { it.category })
        val location = state.permissions.categories[0].permissions.single()
        assertTrue("仅使用期间", location.foregroundOnly)
        assertEquals(now - hour, location.access?.lastAccessBackground)
        val camera = state.permissions.categories[1].permissions.single()
        assertEquals(false to now, camera.granted to camera.deniedSince)
        assertEquals(listOf(p + "INTERNET"), state.permissions.rest.map { it.permission })
        assertEquals(listOf(SpecialAccessType.OVERLAY), state.special)
        assertEquals(emptyList<SpecialUnreadableUi>(), state.specialUnreadable)
        assertNull(state.accessUnreadable)
        assertEquals(ComponentsUi.Idle, state.components)
    }

    @Test
    fun `提示 - 严重的在前；标了信任的排到最后，但还在`() {
        seed()
        viewModel.show(chat)
        assertEquals(listOf(RuleId.R19, RuleId.R03, RuleId.R15), loaded(chat).findings.map { it.rule })
        viewModel.setTrusted(RuleId.R19, true)
        val trusted = await("R19 被信任") { state -> state.findings.any { it.rule == RuleId.R19 && it.trusted } }
        assertEquals(listOf(RuleId.R03, RuleId.R15, RuleId.R19), trusted.findings.map { it.rule })
        assertEquals(Severity.HIGH, trusted.findings.last().severity)
        viewModel.setTrusted(RuleId.R19, false)
        val back = await("取消信任") { state -> state.findings.none { it.trusted } }
        assertEquals(listOf(RuleId.R19, RuleId.R03, RuleId.R15), back.findings.map { it.rule })
    }

    @Test
    fun `别的 App 的提示不会混进来`() {
        seed()
        viewModel.show(maps)
        val state = loaded(maps)
        assertEquals(emptyList<FindingUi>(), state.findings)
        assertEquals(mapsApp.app, state.app)
    }

    @Test
    fun `读不到访问记录和特殊权限 - 带着原因，不当成没有`() {
        packages.result = Reading.Ok(listOf(chatApp))
        appOps.result = Reading.Unavailable(Reading.Reason.NOT_GRANTED, "SecurityException")
        special.result = mapOf(SpecialAccessType.ACCESSIBILITY to Reading.Unavailable(Reading.Reason.UNSUPPORTED, "x"))
        refresh()
        viewModel.show(chat)
        val state = loaded(chat)
        assertEquals(Reading.Reason.NOT_GRANTED, state.accessUnreadable)
        assertEquals(listOf(SpecialUnreadableUi(SpecialAccessType.ACCESSIBILITY, Reading.Reason.UNSUPPORTED)), state.specialUnreadable)
        assertNull(state.permissions.categories.first { it.category == DataCategory.CAMERA }.permissions.single().access)
    }

    @Test
    fun `权限关着却有访问记录的那条提示 - 它点到的操作单独给页面，别的规则的访问依据不算`() {
        seed()
        viewModel.show(chat)
        assertEquals(setOf(OpCatalog.CAMERA), loaded(chat).deniedAlerted)
        viewModel.show(maps)
        assertEquals(emptySet<String>(), loaded(maps).deniedAlerted)
    }

    private fun usageUnreadableWhen(netReading: Reading<List<NetUsage>>, usageReading: Reading<List<UsageDay>>): Boolean {
        net.result = netReading
        usage.result = usageReading
        seed()
        viewModel.show(chat)
        return loaded(chat).usageUnreadable
    }

    @Test
    fun `流量和使用情况都读得到 - 不用说有提示出不来`() {
        assertEquals(false, usageUnreadableWhen(Reading.Ok(emptyList()), Reading.Ok(emptyList())))
    }

    @Test
    fun `只有流量读不到 - 依赖它的提示出不来，要说`() {
        assertEquals(true, usageUnreadableWhen(Reading.Unavailable(Reading.Reason.FAILED, "x"), Reading.Ok(emptyList())))
    }

    @Test
    fun `只有使用情况读不到 - 依赖它的提示出不来，要说`() {
        assertEquals(true, usageUnreadableWhen(Reading.Ok(emptyList()), Reading.Unavailable(Reading.Reason.NOT_GRANTED, "x")))
    }

    @Test
    fun `流量和使用情况都读不到 - 要说`() {
        val denied = Reading.Unavailable(Reading.Reason.NOT_GRANTED, "x")
        assertEquals(true, usageUnreadableWhen(denied, denied))
    }

    @Test
    fun `数据库里没有这个 App - 不是一直加载，是没有记录`() {
        seed()
        viewModel.show("com.example.unknown")
        val state = loaded("com.example.unknown")
        assertNull(state.app)
    }

    @Test
    fun `卸载了的 App - 还查得到，带着卸载时间`() {
        seed()
        packages.result = Reading.Ok(listOf(mapsApp))
        refresh()
        viewModel.show(chat)
        val state = loaded(chat)
        assertEquals(chatApp.app.packageName, state.app?.packageName)
        assertEquals(now, state.removedAt)
    }

    @Test
    fun `离开页面再回来（重新订阅）- 不会先变回加载中`() {
        seed()
        // 没人订阅就立刻停: 模拟"离开超过 5 秒"。
        // 用局部变量，不换掉 viewModel 字段: 准备阶段挂的那个订阅者是到这里才真正开始订阅的，换了字段它会订到新的上面，订阅数就永远不归零。
        val model = AppDetailViewModel(repository, captures, started = SharingStarted.WhileSubscribed(0))
        val first = scope.launch(Dispatchers.Main) { model.state.collect { } }
        model.show(chat)
        val deadline = System.currentTimeMillis() + 10_000
        while (model.state.value.let { it.packageName != chat || it.loading }) {
            if (System.currentTimeMillis() > deadline) throw AssertionError("等不到详情。现在是 ${model.state.value}")
            spinMain(10)
        }
        first.cancel()
        // "没人订阅了 → 停掉上游"要在主线程上走好几步，处理一次消息不够。
        spinMain(300)

        val seen = java.util.concurrent.CopyOnWriteArrayList<AppDetailUiState>()
        val second = scope.launch(Dispatchers.Main) { model.state.collect { seen += it } }
        // 每毫秒看一次: 状态只保留最新的一个，隔久了才看会把中间那个"加载中"漏掉。
        spinMain(500)
        second.cancel()
        assertTrue("回来以后应该收到过内容", seen.isNotEmpty())
        assertEquals("回来以后不应该出现加载中", emptyList<AppDetailUiState>(), seen.filter { it.loading || it.packageName != chat })
        model.stopAndWait()
    }

    @Test
    fun `换去看别的 App - 新内容到之前不会把上一个 App 的内容标成新的`() {
        seed()
        viewModel.show(chat)
        val _ = loaded(chat)
        val seen = java.util.concurrent.CopyOnWriteArrayList<AppDetailUiState>()
        val watcher = scope.launch(Dispatchers.Main) { viewModel.state.collect { seen += it } }
        viewModel.show(maps)
        val _ = loaded(maps)
        watcher.cancel()
        // 每一份内容里，包名和基本信息必须是同一个 App 的。
        for (state in seen) assertEquals(state.packageName, state.app?.packageName)
    }

    @Test
    fun `声明的组件 - 展开时才读，只读一次`() {
        seed()
        components.result = Reading.Ok(AppComponents(listOf("com.example.chat.SyncService"), listOf("com.example.chat.BootReceiver")))
        viewModel.show(chat)
        val _ = loaded(chat)
        assertEquals("没展开就不读", 0, components.calls)
        viewModel.loadComponents()
        val state = await("组件读到了") { it.components is ComponentsUi.Loaded }
        assertEquals(ComponentsUi.Loaded(AppComponents(listOf("com.example.chat.SyncService"), listOf("com.example.chat.BootReceiver"))), state.components)
        viewModel.loadComponents()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(chat), components.asked)
    }

    @Test
    fun `声明的组件读不到 - 带着原因`() {
        seed()
        components.result = Reading.Unavailable(Reading.Reason.FAILED, "NameNotFoundException")
        viewModel.show(chat)
        val _ = loaded(chat)
        viewModel.loadComponents()
        val state = await("读不到") { it.components is ComponentsUi.Unreadable }
        assertEquals(ComponentsUi.Unreadable(Reading.Reason.FAILED), state.components)
    }

    @Test
    fun `换去看别的 App - 上一个 App 的组件不会显示出来`() {
        seed()
        components.result = Reading.Ok(AppComponents(listOf("com.example.chat.SyncService"), emptyList()))
        viewModel.show(chat)
        val _ = loaded(chat)
        viewModel.loadComponents()
        val _ = await("组件读到了") { it.components is ComponentsUi.Loaded }
        viewModel.show(maps)
        assertEquals(ComponentsUi.Idle, loaded(maps).components)
        components.result = Reading.Ok(AppComponents(listOf("com.example.maps.TileService"), emptyList()))
        viewModel.loadComponents()
        val state = await("地图的组件") { it.packageName == maps && it.components is ComponentsUi.Loaded }
        assertEquals(ComponentsUi.Loaded(AppComponents(listOf("com.example.maps.TileService"), emptyList())), state.components)
        assertEquals(listOf(chat, maps), components.asked)
    }

    // ---------------------------------------------------------------- 连接记录

    @Test
    fun `连接记录 - 没抓到过这个应用时是空的；抓到过以后合并去重，最近连过的在前，记着是哪一次`() {
        seed()
        viewModel.show(chat)
        assertEquals(AppConnections.NONE, loaded(chat).connections)

        fun row(packageName: String, host: String, address: String, at: Long) = MergedFlow(
            10_002, packageName, FlowProtocol.TCP, IpAddress.parse(address)!!, 443, host, HostSource.SNI,
            bytesUp = 10, bytesDown = 100, firstSeen = at, lastSeen = at, count = 1,
        )
        val (first, second) = runBlocking {
            val first = captures.start(CaptureScope.All)
            check(captures.recordRows(first, listOf(row(chat, "example.com", "192.0.2.10", now), row(chat, "www.example.org", "192.0.2.20", now + 1), row(maps, "tiles.example.com", "192.0.2.40", now))))
            check(captures.end(first))
            val second = captures.start(CaptureScope.All)
            check(captures.recordRows(second, listOf(row(chat, "example.com", "192.0.2.11", now + 5))))
            first to second
        }
        val state = await("聊天的连接记录") { it.packageName == chat && it.connections.lines.size == 2 && it.connections.sessions == 2 }
        assertEquals(listOf("example.com", "www.example.org"), state.connections.lines.map { it.name })
        val line = state.connections.lines.first()
        assertEquals(2, line.sessions)
        assertEquals(second, line.lastSessionId)
        assertEquals(20L, line.traffic.bytesUp)
        assertEquals(first, state.connections.lines.last().lastSessionId)

        // 换去看地图: 是地图自己的，没有聊天的。
        viewModel.show(maps)
        val other = await("地图的连接记录") { it.packageName == maps && it.connections.lines.isNotEmpty() }
        assertEquals(listOf("tiles.example.com"), other.connections.lines.map { it.name })

        // 删掉一次抓包，那一次的记录就没有了。
        runBlocking { check(captures.delete(first)) }
        val _ = await("地图的连接记录没有了") { it.packageName == maps && it.connections == AppConnections.NONE }
    }
}
