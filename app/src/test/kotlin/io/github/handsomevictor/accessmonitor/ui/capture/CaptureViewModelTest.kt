package io.github.handsomevictor.accessmonitor.ui.capture

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.capture.CaptureDefaults
import io.github.handsomevictor.accessmonitor.capture.CaptureRequest
import io.github.handsomevictor.accessmonitor.capture.CaptureState
import io.github.handsomevictor.accessmonitor.capture.StartRefusal
import io.github.handsomevictor.accessmonitor.capture.StartResult
import io.github.handsomevictor.accessmonitor.capture.StopReason
import io.github.handsomevictor.accessmonitor.core.capture.SessionSort
import io.github.handsomevictor.accessmonitor.core.capture.Traffic
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.net.CaptureScope
import io.github.handsomevictor.accessmonitor.core.net.FlowProtocol
import io.github.handsomevictor.accessmonitor.core.net.HostSource
import io.github.handsomevictor.accessmonitor.core.net.IpAddress
import io.github.handsomevictor.accessmonitor.core.net.MergedFlow
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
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
import io.github.handsomevictor.accessmonitor.data.repo.CaptureRepository
import io.github.handsomevictor.accessmonitor.data.repo.MonitorRepository
import io.github.handsomevictor.accessmonitor.stopAndWait
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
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

/**
 * 抓包页、挑应用的页面和抓包结果页的状态: 开始之前的选择、开始和停止的每一步、没能开始和结束的每一种原因；
 * 记录来自数据库，整理成一次一次的抓包、按应用分组的结果。
 *
 * 用内存里的数据库和真的 [CaptureRepository] 测: 记录是照正常的写法存进去的，不是手写的状态。
 * 抓包的服务用 [FakeCaptureControl] 顶替: 不建 VPN，状态由测试摆。
 */
@RunWith(AndroidJUnit4::class)
class CaptureViewModelTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour
    private var now = 20_000 * day + 10 * hour
    private var zone = ZoneId.of("UTC")
    private val packages = FakePackageGateway()
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private lateinit var db: InMemoryDatabase
    private lateinit var repository: MonitorRepository
    private lateinit var captures: CaptureRepository
    private lateinit var viewModel: CaptureViewModel
    private val stepped = ArrayList<CaptureViewModel>()
    private val control = FakeCaptureControl()
    private val grants = MutableStateFlow<Grants?>(null)
    private var channelOn: Boolean? = null
    private val retention = MutableStateFlow(RetentionPeriod.DAYS_90)

    private val chat = "com.example.chat"
    private val maps = "com.example.maps"
    private val old = "com.example.old"

    /** 顶替本应用自己的包名。 */
    private val own = "com.example.watchful"

    /** 手机上哪些应用是浏览器。测试自己换。 */
    @Volatile
    private var browsers: suspend () -> Set<String> = { emptySet() }

    @Before
    fun open() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = InMemoryDatabase(context)
        val pipeline = RefreshPipeline(
            db.database, packages, FakeSpecialAccessGateway(), FakeAppOpsGateway(), FakeNetStatsGateway(), FakeUsageGateway(),
            rules = { emptyList() }, clock = { now },
        )
        repository = MonitorRepository(db.database, pipeline, FakeComponentGateway(), clock = { now })
        captures = CaptureRepository(db.database, clock = { now })
        viewModel = CaptureViewModel(
            captures, repository, control, grants,
            channelOn = { channelOn }, retention = retention, browsers = { browsers() }, ownPackage = own,
            clock = { now }, zone = { zone }, started = SharingStarted.Eagerly,
        )
        // 页面在的时候一直有人订阅；这里模拟它。
        scope.launch(Dispatchers.Main) { viewModel.page.collect { } }
        scope.launch(Dispatchers.Main) { viewModel.picker.collect { } }
        scope.launch(Dispatchers.Main) { viewModel.session.collect { } }
    }

    @After
    fun close() {
        // 先等协程都停了再关数据库，见 stopAndWait 的说明。
        viewModel.stopAndWait()
        stepped.forEach { it.stopAndWait() }
        scope.stopAndWait()
        db.close()
    }

    private fun <T> await(what: String, read: () -> T, done: (T) -> Boolean): T {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            val state = read()
            if (done(state)) return state
            Thread.sleep(10)
        }
        throw AssertionError("等不到: $what。现在是 ${read()}")
    }

    private fun history(what: String, done: (CaptureUiState) -> Boolean) = await(what, { viewModel.page.value }, done)

    private fun picker(what: String, done: (PickerUiState) -> Boolean) = await(what, { viewModel.picker.value }, done)

    private fun session(what: String, done: (SessionUiState) -> Boolean) = await(what, { viewModel.session.value }, done)

    /**
     * 另建一个页面状态，算页面内容的那一步不换线程，并记下它发出来的每一个状态。
     *
     * 不换线程时，每改一样东西（抓包的状态、页面自己记的事），页面的新内容在那一行返回之前就发出来了:
     * 先后改两样，中间那一刻的内容一定会发出来、被记下。换了线程的话那一刻常常被合并掉，碰不碰得上靠运气。
     */
    private fun stepByStep(through: CaptureControl = control): Pair<CaptureViewModel, List<CaptureUiState>> {
        val inline = CaptureViewModel(
            captures, repository, through, grants,
            retention = retention, clock = { now }, zone = { zone }, compute = Dispatchers.Unconfined, started = SharingStarted.Eagerly,
        )
        stepped += inline
        val emitted = CopyOnWriteArrayList<CaptureUiState>()
        scope.launch(Dispatchers.Unconfined) { inline.page.collect { emitted += it } }
        // 等数据库的第一批结果都到了再开始: 之后没有别的线程在往里送东西。
        val _ = await("第一批结果", { inline.page.value to inline.picker.value }) { (page, picker) -> !page.loading && !picker.loading }
        return inline to emitted
    }

    /**
     * 值马上变、通知晚到的状态: 读 [value] 是新的，订阅它的人要等 [deliver] 才收到。
     * 模拟"状态已经变了，但别的线程还没来得及把新状态送到算页面内容的地方"。
     */
    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    private class LateState(private val now: StateFlow<CaptureState>) : StateFlow<CaptureState> {
        private val delivered = MutableStateFlow(now.value)

        fun deliver() {
            delivered.value = now.value
        }

        override val value: CaptureState get() = now.value
        override val replayCache: List<CaptureState> get() = delivered.replayCache
        override suspend fun collect(collector: FlowCollector<CaptureState>): Nothing = delivered.collect(collector)
    }

    private fun app(name: String, uid: Int, label: String, version: Long, launcher: Boolean = true) = AppState(
        AppRecord(name, uid, label, version, "1", isSystem = !launcher, hasLauncher = launcher, installer = null, signingSha256 = setOf("aa11"), targetSdk = 35, firstInstall = 1, lastUpdate = 1),
        emptyMap(),
    )

    /** 应用列表里放进这些应用。 */
    private fun install(vararg apps: AppState) = runBlocking {
        packages.result = Reading.Ok(apps.toList())
        val _ = repository.refresh(RefreshTrigger.MANUAL)
    }

    /** 抓包的服务那边说"开始抓了"。 */
    private fun running(sessionId: Long, endsAt: Long? = now + 30 * minute, scope: CaptureScope = CaptureScope.All) {
        control.current.value = CaptureState.Running(sessionId, now, endsAt, scope)
    }

    private fun row(
        packageName: String?,
        host: String?,
        address: String,
        up: Long,
        down: Long,
        port: Int = 443,
        uid: Int = 10_001,
        count: Long = 1,
        first: Long = now,
        last: Long = first,
    ) = MergedFlow(
        uid, packageName, FlowProtocol.TCP, IpAddress.parse(address)!!, port, host,
        if (host == null) HostSource.NONE else HostSource.SNI, up, down, first, last, count,
    )

    /**
     * 两次抓包。第一次抓的是全部应用，正常结束（20 分钟）: 聊天、地图、一个应用列表里没有的、一条认不出是谁的。
     * 第二次只抓聊天，没有结束。应用列表里有聊天和地图。
     */
    private fun seed(): Pair<Long, Long> = runBlocking {
        packages.result = Reading.Ok(listOf(app(chat, 10_002, "Chat", 201), app(maps, 10_001, "Maps", 420)))
        val _ = repository.refresh(RefreshTrigger.MANUAL)
        val first = captures.start(CaptureScope.All)
        check(
            captures.recordRows(
                first,
                listOf(
                    row(chat, "example.com", "192.0.2.10", up = 100, down = 1_000, count = 2, first = now + minute, last = now + 5 * minute),
                    row(chat, "example.com", "192.0.2.11", up = 10, down = 100, first = now + 2 * minute),
                    row(chat, null, "198.51.100.7", up = 5, down = 5, port = 853, first = now + 3 * minute),
                    row(maps, "tiles.example.com", "192.0.2.40", up = 2_000, down = 90_000, first = now + minute),
                    row(old, "legacy.example.net", "203.0.113.9", up = 1, down = 2, uid = 10_050, first = now + minute),
                    row(null, null, "203.0.113.53", up = 20, down = 30, port = 53, uid = 1_051, first = now + minute),
                ),
            ),
        )
        now += 20 * minute
        check(captures.end(first))
        now += day
        val second = captures.start(CaptureScope.Selected(setOf(chat)))
        check(captures.recordRows(second, listOf(row(chat, "example.com", "192.0.2.10", up = 7, down = 70))))
        now += hour
        first to second
    }

    // ---------------------------------------------------------------- 抓包页

    @Test
    fun `库是空的 - 读完以后没有抓包，不是一直在加载`() {
        assertTrue("一开始还没读到", CaptureUiState().loading)
        val state = history("第一批结果") { !it.loading }
        assertEquals(emptyList<Any>(), state.sessions)
    }

    @Test
    fun `以前的抓包 - 新的在前，每一次有时长、范围、几个应用、几个域名、多少流量`() {
        val (first, second) = seed()
        val state = history("两次抓包和它们的记录") { it.sessions.size == 2 && it.sessions.none { line -> line.empty } }
        assertEquals(listOf(second, first), state.sessions.map { it.id })
        assertEquals(now / day, state.today)

        val unfinished = state.sessions[0]
        // 没有结束时间: 不知道持续了多久，不当成正在进行。
        assertNull(unfinished.durationMs)
        assertEquals(setOf(chat), unfinished.selected)
        assertEquals(1, unfinished.apps)
        assertEquals(1, unfinished.hosts)
        assertEquals(Traffic(connections = 1, bytesUp = 7, bytesDown = 70), unfinished.traffic)

        val finished = state.sessions[1]
        assertEquals(20 * minute, finished.durationMs)
        assertNull("抓的是全部应用", finished.selected)
        assertEquals("认不出是谁的那一条不算一个应用", 3, finished.apps)
        assertTrue(finished.unknownOwner)
        assertEquals(3, finished.hosts)
        assertEquals(2, finished.bareAddresses)
        assertEquals(Traffic(connections = 7, bytesUp = 2_136, bytesDown = 91_137), finished.traffic)
    }

    @Test
    fun `一条连接都没有记到的抓包也列出来`() {
        val id = runBlocking { captures.start(CaptureScope.All).also { check(captures.end(it)) } }
        // 开始和结束是先后两次写入，界面可能先看到"还没结束"的那一刻: 等到结束时间也到了。
        val state = history("一次空的、已经结束的抓包") { it.sessions.singleOrNull()?.durationMs != null }
        assertEquals(listOf(id), state.sessions.map { it.id })
        assertTrue(state.sessions.single().empty)
        assertEquals(0L, state.sessions.single().durationMs)
    }

    // ---------------------------------------------------------------- 抓包结果页

    @Test
    fun `一次抓包的结果 - 按应用分组，流量多的在前；名称来自应用列表，查不到的没有名称；认不出的在最后`() {
        val (first, _) = seed()
        viewModel.showSession(first)
        val state = session("第一次抓包的结果") { it.sessionId == first && !it.loading && it.apps.size == 4 && it.apps[0].name == "Maps" }
        assertEquals(first, state.session?.id)
        assertEquals(listOf("Maps", "Chat", null, null), state.apps.map { it.name })
        assertEquals(listOf(maps, chat, old, null), state.apps.map { it.packageName })
        assertEquals(listOf(420L, 201L, 0L, 0L), state.apps.map { it.versionCode })

        // 聊天: 同一个域名的两个地址合成一行，不知道域名的单独列。
        val group = state.apps[1].group
        assertEquals(listOf("example.com"), group.hosts.map { it.name })
        assertEquals(listOf("192.0.2.10", "192.0.2.11"), group.hosts.single().endpoints.map { it.address })
        assertEquals(Traffic(connections = 3, bytesUp = 110, bytesDown = 1_100), group.hosts.single().traffic)
        assertEquals(listOf("198.51.100.7"), group.addresses.map { it.name })
        // 每一组加起来就是这一次的合计。
        assertEquals(state.session?.traffic?.bytes, state.apps.sumOf { it.group.traffic.bytes })
    }

    @Test
    fun `换去看另一次 - 新内容到之前靠编号区分，到了以后是那一次的`() {
        val (first, second) = seed()
        viewModel.showSession(first)
        val _ = session("第一次") { it.sessionId == first && !it.loading }
        viewModel.showSession(second)
        val state = session("第二次") { it.sessionId == second && !it.loading }
        assertEquals(listOf("Chat"), state.apps.map { it.name })
        assertNull(state.session?.durationMs)
    }

    @Test
    fun `库里没有这一次 - 不是一直在加载，概况是空的`() {
        viewModel.showSession(404)
        val state = session("没有这一次") { it.sessionId == 404L && !it.loading }
        assertNull(state.session)
        assertEquals(emptyList<Any>(), state.apps)
    }

    @Test
    fun `删除一次抓包 - 列表里没有它了，结果页变成没有这一次；别的不动`() {
        val (first, second) = seed()
        viewModel.showSession(first)
        val _ = session("第一次") { it.sessionId == first && it.session != null }

        viewModel.delete(first)
        val state = session("删掉以后") { it.sessionId == first && !it.loading && it.session == null }
        assertEquals(emptyList<Any>(), state.apps)
        val left = history("只剩第二次") { it.sessions.size == 1 }
        assertEquals(listOf(second), left.sessions.map { it.id })
        assertFalse(left.sessions.single().empty)
        assertEquals(listOf(second), runBlocking { captures.allFlows.first() }.map { it.sessionId }.distinct())
    }

    // ---------------------------------------------------------------- 开始之前

    @Test
    fun `一打开 - 可以开始，30 分钟，全部应用，没有要说的事`() {
        val state = history("第一批结果") { !it.loading }
        assertEquals(CapturePhase.Ready, state.phase)
        assertEquals(CaptureDefaults.DEFAULT_DURATION_MINUTES, state.setup.durationMinutes)
        assertEquals(30, state.setup.durationMinutes)
        assertFalse(state.setup.unlimited)
        assertEquals(ScopeMode.ALL, state.setup.mode)
        assertTrue(state.setup.canStart)
        assertNull(state.problem)
        assertNull(state.ended)
        assertNull(state.live)
        assertEquals(StopNotification.SHOWN, state.notification)
    }

    @Test
    fun `开始区不等数据库 - 第一批结果还没到时已经是可以开始的样子`() {
        // 刚建出来、什么都还没读: 页面拿到的第一个状态。
        val first = CaptureViewModel(captures, repository, control, grants, started = SharingStarted.Lazily).page.value
        assertTrue(first.loading)
        assertEquals(CapturePhase.Ready, first.phase)
        assertTrue(first.setup.canStart)
    }

    @Test
    fun `正在抓的时候打开页面 - 第一眼就是正在抓，不会先闪一下开始按钮`() {
        running(sessionId = 7, endsAt = null)
        val first = CaptureViewModel(captures, repository, control, grants, started = SharingStarted.Lazily).page.value
        assertEquals(CapturePhase.Running(sessionId = 7, startedAt = now, endsAt = null, selected = null), first.phase)
    }

    @Test
    fun `选时长 - 四个选项都能选，不在选项里的不理`() {
        for (minutes in listOf(10, 60, CaptureDefaults.UNLIMITED, 30)) {
            viewModel.setDuration(minutes)
            val state = history("选了 $minutes") { it.setup.durationMinutes == minutes }
            assertEquals(minutes == CaptureDefaults.UNLIMITED, state.setup.unlimited)
        }
        viewModel.setDuration(45)
        viewModel.setDuration(-1)
        viewModel.setDuration(10)
        assertEquals(10, history("最后选的 10") { it.setup.durationMinutes == 10 }.setup.durationMinutes)
    }

    @Test
    fun `点开始 - 照选的时长和全部应用去开始，页面变成正在开始，然后正在抓`() {
        viewModel.setDuration(60)
        viewModel.start()
        assertEquals(listOf(CaptureRequest(CaptureScope.All, 60)), control.requests)
        val _ = history("正在开始") { it.phase == CapturePhase.Starting }

        running(sessionId = 5, endsAt = now + hour)
        val state = history("正在抓") { it.phase is CapturePhase.Running }
        assertEquals(CapturePhase.Running(sessionId = 5, startedAt = now, endsAt = now + hour, selected = null), state.phase)
        assertNull(state.problem)
        assertNull(state.ended)
    }

    @Test
    fun `不限时 - 请求里是不限时，正在抓时没有自动停止的时刻`() {
        viewModel.setDuration(CaptureDefaults.UNLIMITED)
        viewModel.start()
        assertEquals(listOf(CaptureRequest(CaptureScope.All, CaptureDefaults.UNLIMITED)), control.requests)
        assertNull(control.requests.single().durationMs)
        running(sessionId = 5, endsAt = null)
        val phase = history("正在抓") { it.phase is CapturePhase.Running }.phase as CapturePhase.Running
        assertNull(phase.endsAt)
    }

    // ---------------------------------------------------------------- 系统的同意

    @Test
    fun `系统还没允许 - 先停在说明上，不算出错；取消就回到可以开始`() {
        control.answer = StartResult.NeedsConsent
        viewModel.start()
        val state = history("等着看说明") { it.phase == CapturePhase.Consent }
        assertNull("这不是错误", state.problem)
        assertEquals(control.consent, viewModel.consentIntent())

        viewModel.cancelConsent()
        val back = history("取消以后") { it.phase == CapturePhase.Ready }
        assertNull(back.problem)
        assertEquals("取消不会再去开始一次", 1, control.requests.size)
    }

    @Test
    fun `在系统的确认框里同意了 - 接着开始，用的还是原来选的`() {
        viewModel.setDuration(10)
        control.answer = StartResult.NeedsConsent
        viewModel.start()
        val _ = history("等着看说明") { it.phase == CapturePhase.Consent }

        control.answer = StartResult.Started
        viewModel.onConsentResult(granted = true)
        assertEquals(listOf(CaptureRequest(CaptureScope.All, 10), CaptureRequest(CaptureScope.All, 10)), control.requests)
        val state = history("正在开始") { it.phase == CapturePhase.Starting }
        assertNull(state.problem)
    }

    @Test
    fun `在系统的确认框里没同意 - 回到可以开始，写明原因；再点一次开始就不提了`() {
        control.answer = StartResult.NeedsConsent
        viewModel.start()
        viewModel.onConsentResult(granted = false)
        val state = history("没同意") { it.problem != null }
        assertEquals(StartProblem.CONSENT_DECLINED, state.problem)
        assertEquals(CapturePhase.Ready, state.phase)
        assertEquals("没同意不会自己再去开始", 1, control.requests.size)

        // 可以重试。
        viewModel.start()
        val again = history("又到了说明") { it.phase == CapturePhase.Consent }
        assertNull(again.problem)
    }

    @Test
    fun `系统的确认框打不开 - 写明原因，不卡在说明上`() {
        control.answer = StartResult.NeedsConsent
        viewModel.start()
        viewModel.onConsentUnavailable()
        val state = history("打不开") { it.problem != null }
        assertEquals(StartProblem.CONSENT_UNAVAILABLE, state.problem)
        assertEquals(CapturePhase.Ready, state.phase)
    }

    // ---------------------------------------------------------------- 没能开始

    @Test
    fun `当场被拒绝 - 每一种原因都对得上，页面还是可以开始的样子`() {
        val expected = mapOf(
            StartRefusal.ALREADY_RUNNING to StartProblem.ALREADY_RUNNING,
            StartRefusal.NO_NETWORK_PERMISSION to StartProblem.NO_NETWORK_PERMISSION,
            StartRefusal.OTHER_VPN_ACTIVE to StartProblem.OTHER_VPN_ACTIVE,
            StartRefusal.NO_NETWORK to StartProblem.NO_NETWORK,
            StartRefusal.NO_APP_TO_CAPTURE to StartProblem.NO_APP_TO_CAPTURE,
            StartRefusal.NOT_IN_FOREGROUND to StartProblem.NOT_IN_FOREGROUND,
        )
        assertEquals("每一种拒绝都要有说法", StartRefusal.entries.toSet(), expected.keys)
        for ((refusal, problem) in expected) {
            control.answer = StartResult.Refused(refusal)
            viewModel.start()
            val state = history("$refusal") { it.problem == problem }
            assertEquals(CapturePhase.Ready, state.phase)
            assertNull(state.ended)
        }
    }

    @Test
    fun `抓包的服务后来才说不行 - 也写出原因；关掉以后不再显示`() {
        viewModel.start()
        val _ = history("正在开始") { it.phase == CapturePhase.Starting }
        // 服务起来以后才发现没有网。
        control.current.value = CaptureState.Refused(StartRefusal.NO_NETWORK)
        val state = history("没有网") { it.problem != null }
        assertEquals(StartProblem.NO_NETWORK, state.problem)
        assertEquals(CapturePhase.Ready, state.phase)

        viewModel.dismiss()
        val _ = history("关掉了") { it.problem == null }
    }

    // ---------------------------------------------------------------- 只抓选中的应用

    @Test
    fun `只抓选中的应用、一个都没选 - 不能开始，点了也不会去开始`() {
        install(app(chat, 10_002, "Chat", 201), app(maps, 10_001, "Maps", 420))
        viewModel.setScopeMode(ScopeMode.ONLY)
        val state = history("只抓选中的") { it.setup.mode == ScopeMode.ONLY }
        assertFalse(state.setup.canStart)
        assertEquals(0, state.setup.selected)

        viewModel.start()
        assertEquals(emptyList<CaptureRequest>(), control.requests)
        assertEquals(CapturePhase.Ready, viewModel.page.value.phase)
        assertNull(viewModel.page.value.problem)

        // 改回全部应用就能开始了。
        viewModel.setScopeMode(ScopeMode.ALL)
        assertTrue(history("全部应用") { it.setup.mode == ScopeMode.ALL }.setup.canStart)
    }

    @Test
    fun `选了应用 - 页面上有几个、是谁；开始时只抓它们；正在抓时带着选中的是谁和它们的名称`() {
        install(app(chat, 10_002, "Chat", 201), app(maps, 10_001, "Maps", 420))
        viewModel.toggleApp(maps)
        viewModel.toggleApp(chat)
        val state = history("选了两个") { it.setup.selected == 2 && it.setup.selectedNames.size == 2 }
        assertEquals("在挑应用，范围就是只抓选中的", ScopeMode.ONLY, state.setup.mode)
        assertTrue(state.setup.canStart)
        assertEquals("按名称排", listOf("Chat", "Maps"), state.setup.selectedNames)

        viewModel.start()
        assertEquals(listOf(CaptureRequest(CaptureScope.Selected(setOf(chat, maps)), 30)), control.requests)
        running(sessionId = 3, scope = CaptureScope.Selected(setOf(chat, maps)))
        val live = history("正在抓，名称也到了") { it.phase is CapturePhase.Running && it.names.size == 2 }
        assertEquals(setOf(chat, maps), (live.phase as CapturePhase.Running).selected)
        assertEquals(mapOf(chat to "Chat", maps to "Maps"), live.names)
    }

    @Test
    fun `范围里的应用的名称 - 只带用得上的；已经卸载的和没有名称的不在里面，由界面写包名`() {
        val (_, second) = seed()
        // 第二次只抓了聊天。地图装着但没被选中；选中过的另一个已经卸载。
        val state = history("两次抓包和名称") { it.sessions.size == 2 && it.names.isNotEmpty() }
        assertEquals(mapOf(chat to "Chat"), state.names)

        viewModel.showSession(second)
        val result = session("第二次的结果") { it.sessionId == second && !it.loading && it.names.isNotEmpty() }
        assertEquals(setOf(chat), result.session?.selected)
        assertEquals(mapOf(chat to "Chat"), result.names)

        // 没有名称的应用: 不放一个空名称进去。
        install(app(chat, 10_002, "", 201))
        assertEquals(emptyMap<String, String>(), history("聊天没有名称了") { it.names.isEmpty() }.names)
    }

    @Test
    fun `抓的是全部应用 - 不带任何名称`() {
        val (first, second) = seed()
        viewModel.delete(second)
        val state = history("只剩抓全部应用的那一次") { it.sessions.map { line -> line.id } == listOf(first) && it.names.isEmpty() }
        assertNull(state.sessions.single().selected)
        assertEquals(emptyMap<String, String>(), state.names)
    }

    @Test
    fun `再点一次是取消；来回切范围不丢选中的；全部取消以后一个都没有`() {
        install(app(chat, 10_002, "Chat", 201), app(maps, 10_001, "Maps", 420))
        viewModel.toggleApp(chat)
        viewModel.toggleApp(maps)
        viewModel.toggleApp(chat)
        assertEquals(1, history("只剩地图") { it.setup.selectedNames == listOf("Maps") }.setup.selected)

        viewModel.setScopeMode(ScopeMode.ALL)
        viewModel.setScopeMode(ScopeMode.ONLY)
        assertEquals(1, history("切回来还在") { it.setup.mode == ScopeMode.ONLY }.setup.selected)

        viewModel.clearSelection()
        val state = history("全部取消") { it.setup.selected == 0 }
        assertFalse(state.setup.canStart)
    }

    @Test
    fun `选了以后又卸载掉的应用 - 不算在选了几个里，也不交给抓包`() {
        install(app(chat, 10_002, "Chat", 201), app(maps, 10_001, "Maps", 420))
        viewModel.toggleApp(chat)
        viewModel.toggleApp(maps)
        val _ = history("选了两个") { it.setup.selected == 2 }

        install(app(maps, 10_001, "Maps", 420))
        val state = history("聊天卸载了") { it.setup.selected == 1 && it.setup.selectedNames.size == 1 }
        assertEquals(listOf("Maps"), state.setup.selectedNames)
        viewModel.start()
        assertEquals(listOf(CaptureRequest(CaptureScope.Selected(setOf(maps)), 30)), control.requests)
    }

    @Test
    fun `选中的名称很多 - 只带前三个，数目是全部的`() {
        install(*(1..5).map { app("com.example.app$it", 10_100 + it, "App $it", 1) }.toTypedArray())
        for (index in 1..5) viewModel.toggleApp("com.example.app$index")
        val state = history("选了五个") { it.setup.selected == 5 && it.setup.selectedNames.size == CaptureViewModel.NAMES_SHOWN }
        assertEquals(listOf("App 1", "App 2", "App 3"), state.setup.selectedNames)
    }

    // ---------------------------------------------------------------- 挑应用的页面

    @Test
    fun `挑应用 - 桌面上有图标的在前，按名称排；没有图标的单独一组；同名的和没有名称的写包名`() {
        install(
            app(maps, 10_001, "maps", 420),
            app(chat, 10_002, "Chat", 201),
            app("com.example.notes.b", 10_004, "Notes", 2),
            app("com.example.notes.a", 10_003, "Notes", 1),
            app("com.example.sys.part", 1_000, "System Part", 37, launcher = false),
            app("com.example.sys.nolabel", 1_001, "", 37, launcher = false),
        )
        viewModel.toggleApp(chat)
        val state = picker("应用列表") { !it.loading && it.total == 6 && it.selected == 1 }
        assertEquals(listOf("Chat", "maps", "Notes", "Notes"), state.apps.map { it.name })
        assertEquals("同名的按包名排", listOf(chat, maps, "com.example.notes.a", "com.example.notes.b"), state.apps.map { it.packageName })
        assertEquals(listOf(false, false, true, true), state.apps.map { it.showPackage })
        assertEquals(listOf(true, false, false, false), state.apps.map { it.selected })
        assertEquals(listOf(201L, 420L, 1L, 2L), state.apps.map { it.versionCode })
        // 没有名称的写包名。
        assertEquals(listOf("com.example.sys.nolabel", "System Part"), state.hidden.map { it.name })
        assertEquals(listOf(true, false), state.hidden.map { it.showPackage })
        assertFalse(state.noMatch)
    }

    @Test
    fun `挑应用时搜索 - 按名称或者包名找，不分大小写；搜不到时说搜不到；选了几个不跟着搜索变`() {
        install(
            app(chat, 10_002, "Chat", 201),
            app(maps, 10_001, "Maps", 420),
            app("com.example.sys.part", 1_000, "System Part", 37, launcher = false),
        )
        viewModel.toggleApp(chat)
        val _ = picker("应用列表") { it.total == 3 && it.selected == 1 }

        viewModel.onPickerQuery(" MAP ")
        assertEquals(" MAP ", viewModel.pickerQuery)
        val byName = picker("按名称") { it.apps.size == 1 && it.hidden.isEmpty() }
        assertEquals(listOf(maps), byName.apps.map { it.packageName })
        assertEquals("选的那个不在搜索结果里，数目照样是 1", 1, byName.selected)

        viewModel.onPickerQuery("example.sys")
        val byPackage = picker("按包名") { it.apps.isEmpty() && it.hidden.size == 1 }
        assertEquals(listOf("System Part"), byPackage.hidden.map { it.name })

        viewModel.onPickerQuery("zzz")
        val none = picker("搜不到") { it.apps.isEmpty() && it.hidden.isEmpty() }
        assertTrue(none.noMatch)
        assertEquals(3, none.total)

        viewModel.onPickerQuery("")
        assertEquals(2, picker("清掉以后") { it.apps.size == 2 }.apps.size)
    }

    @Test
    fun `应用列表是空的 - 不是搜不到，也不是一直在加载`() {
        val state = picker("读完了") { !it.loading }
        assertEquals(0, state.total)
        assertFalse(state.noMatch)
    }

    // ---------------------------------------------------------------- 停止

    @Test
    fun `点停止 - 请求停止一次；正在停止时再点没有用`() {
        running(sessionId = 9)
        val _ = history("正在抓") { it.phase is CapturePhase.Running }
        viewModel.stop()
        assertEquals(1, control.stops)
        val state = history("正在停止") { it.phase == CapturePhase.Stopping }
        assertNull("还没停完，不说已经停止", state.ended)

        // 这时再请求开始是被拒绝的（已经在抓），页面不会回到可以开始。
        control.answer = StartResult.Refused(StartRefusal.ALREADY_RUNNING)
        control.current.value = CaptureState.Stopping(StopReason.USER, 9)
        assertEquals(CapturePhase.Stopping, viewModel.page.value.phase)
    }

    @Test
    fun `没有在抓时点停止 - 什么都不变`() {
        viewModel.stop()
        assertEquals(CapturePhase.Ready, history("还是可以开始") { !it.loading }.phase)
        assertNull(viewModel.page.value.ended)
    }

    @Test
    fun `停了以后 - 每一种结束的原因都带出来，连同那一次的编号`() {
        for (reason in StopReason.entries) {
            running(sessionId = 40)
            val _ = history("正在抓") { it.phase is CapturePhase.Running }
            control.current.value = CaptureState.Stopped(reason, 40)
            val state = history("$reason") { it.ended?.reason == reason }
            assertEquals(CaptureEnded(reason, 40), state.ended)
            assertEquals("停了以后又可以开始", CapturePhase.Ready, state.phase)
            assertNull(state.problem)
        }
    }

    @Test
    fun `VPN 没建起来 - 没有那一次的编号，也就没有结果可看`() {
        viewModel.start()
        control.current.value = CaptureState.Stopped(StopReason.START_FAILED, null)
        val state = history("没建起来") { it.ended != null }
        assertEquals(CaptureEnded(StopReason.START_FAILED, null), state.ended)
    }

    @Test
    fun `结束的说明 - 关掉以后不再显示；下一次结束照样显示`() {
        control.current.value = CaptureState.Stopped(StopReason.TIME_UP, 40)
        val _ = history("到时间") { it.ended != null }
        viewModel.dismiss()
        val _ = history("关掉了") { it.ended == null }

        // 再抓一次、再停。
        viewModel.start()
        running(sessionId = 41)
        control.current.value = CaptureState.Stopped(StopReason.USER, 41)
        assertEquals(CaptureEnded(StopReason.USER, 41), history("第二次停了") { it.ended?.sessionId == 41L }.ended)
    }

    @Test
    fun `关掉以后，下一次的结果和上一次一模一样 - 照样显示`() {
        control.current.value = CaptureState.Stopped(StopReason.START_FAILED, null)
        val _ = history("没建起来") { it.ended != null }
        viewModel.dismiss()
        val _ = history("关掉了") { it.ended == null }

        viewModel.start()
        val _ = history("正在开始") { it.phase == CapturePhase.Starting }
        control.current.value = CaptureState.Stopped(StopReason.START_FAILED, null)
        assertEquals(CaptureEnded(StopReason.START_FAILED, null), history("又没建起来") { it.ended != null }.ended)
    }

    @Test
    fun `重新开始 - 上一次是怎么结束的不再显示`() {
        control.current.value = CaptureState.Stopped(StopReason.REVOKED, 40)
        val _ = history("被断开") { it.ended != null }
        viewModel.start()
        val state = history("正在开始") { it.phase == CapturePhase.Starting }
        assertNull(state.ended)
    }

    @Test
    fun `关掉结束的说明以后再点开始 - 发出来的每一个状态都不带上一次的说明`() {
        val (inline, emitted) = stepByStep()
        val back = ArrayList<CaptureEnded>()
        // 连着几次，每一次都是: 停了、关掉说明、再点开始。
        for (id in 40L..44L) {
            control.current.value = CaptureState.Stopped(StopReason.TIME_UP, id)
            assertEquals(CaptureEnded(StopReason.TIME_UP, id), inline.page.value.ended)
            inline.dismiss()
            assertNull(inline.page.value.ended)

            val before = emitted.size
            inline.start()
            val after = emitted.drop(before)
            assertEquals("点开始以后发出来的最后一个状态", CapturePhase.Starting, after.last().phase)
            back += after.mapNotNull { it.ended }
        }
        assertEquals("点了开始以后，已经关掉的说明又出现了", emptyList<CaptureEnded>(), back)
    }

    @Test
    fun `在系统的确认框里同意以后 - 从说明直接到正在开始，中间不回到可以开始`() {
        val (inline, emitted) = stepByStep()
        control.answer = StartResult.NeedsConsent
        inline.start()
        assertEquals(CapturePhase.Consent, inline.page.value.phase)

        control.answer = StartResult.Started
        val before = emitted.size
        inline.onConsentResult(granted = true)
        assertEquals(listOf<CapturePhase>(CapturePhase.Starting), emitted.drop(before).map { it.phase }.distinct())
    }

    @Test
    fun `新状态的通知晚到 - 点了开始以后不拿还没换掉的旧状态去配，上一次的说明不会再出现`() {
        val late = LateState(control.current)
        val (inline, emitted) = stepByStep(object : CaptureControl by control {
            override val state: StateFlow<CaptureState> get() = late
        })
        control.current.value = CaptureState.Stopped(StopReason.TIME_UP, 40)
        late.deliver()
        assertEquals(CaptureEnded(StopReason.TIME_UP, 40), inline.page.value.ended)
        inline.dismiss()
        assertNull(inline.page.value.ended)

        // 状态已经是"正在开始"，通知还没送到: 这时页面自己记的事先变了。
        val before = emitted.size
        inline.start()
        assertEquals(CaptureState.Starting(CaptureScope.All), late.value)
        assertEquals(emptyList<CaptureEnded>(), emitted.drop(before).mapNotNull { it.ended })
        assertNull(inline.page.value.ended)

        late.deliver()
        assertEquals(CapturePhase.Starting, inline.page.value.phase)
        assertEquals(emptyList<CaptureEnded>(), emitted.drop(before).mapNotNull { it.ended })
    }

    // ---------------------------------------------------------------- 正在进行的那一次

    @Test
    fun `正在抓的那一次 - 不在以前的抓包里，目前记到的跟着库里的记录变；停了以后才进以前的抓包`() {
        val (first, second) = seed()
        // 没有在抓: 没有结束时间的那一次是"没有正常结束"，列在以前的抓包里。
        val idle = history("两次都在") { it.sessions.size == 2 && it.sessions.none { line -> line.empty } }
        assertNull(idle.live)

        running(sessionId = second, scope = CaptureScope.Selected(setOf(chat)))
        val live = history("正在抓第二次") { it.live != null && it.sessions.size == 1 }
        assertEquals(listOf(first), live.sessions.map { it.id })
        assertEquals(second, live.live?.id)
        assertEquals(1, live.live?.hosts)

        // 抓包那边又写进来一条: 不用谁去查，页面自己跟着变。
        runBlocking { check(captures.recordRows(second, listOf(row(chat, "api.example.net", "192.0.2.99", up = 1, down = 1)))) }
        assertEquals(2, history("多了一个域名") { it.live?.hosts == 2 }.live?.hosts)

        // 正在停止时它也还不算以前的。
        viewModel.stop()
        val stopping = history("正在停止") { it.phase == CapturePhase.Stopping }
        assertEquals(listOf(first), stopping.sessions.map { it.id })

        runBlocking { check(captures.end(second)) }
        control.current.value = CaptureState.Stopped(StopReason.USER, second)
        val done = history("停了") { it.ended != null && it.sessions.size == 2 && it.sessions[0].durationMs != null }
        assertEquals(listOf(second, first), done.sessions.map { it.id })
        assertNull(done.live)
        assertTrue("有结束时间了", done.sessions[0].durationMs != null)
    }

    @Test
    fun `正在开始、库里还没有这一次 - 没有目前记到的，以前的抓包照常`() {
        val id = runBlocking { captures.start(CaptureScope.All).also { check(captures.end(it)) } }
        viewModel.start()
        val state = history("正在开始") { it.phase == CapturePhase.Starting && it.sessions.size == 1 }
        assertEquals(listOf(id), state.sessions.map { it.id })
        assertNull(state.live)
    }

    // ---------------------------------------------------------------- 通知

    @Test
    fun `通知 - 没给权限是发不出来；只关了这一类是另一种；不知道的不说成发不出来`() {
        assertEquals(StopNotification.SHOWN, history("还不知道") { !it.loading }.notification)

        grants.value = Grants(appOpsStats = false, usageAccess = false, notifications = false)
        assertEquals(StopNotification.BLOCKED, history("没给权限") { it.notification != StopNotification.SHOWN }.notification)

        grants.value = Grants(appOpsStats = false, usageAccess = false, notifications = true)
        assertEquals(StopNotification.SHOWN, history("给了") { it.notification == StopNotification.SHOWN }.notification)

        channelOn = false
        viewModel.refreshChannel()
        assertEquals(StopNotification.CHANNEL_OFF, history("这一类关着") { it.notification != StopNotification.SHOWN }.notification)

        channelOn = true
        viewModel.refreshChannel()
        assertEquals(StopNotification.SHOWN, history("打开了") { it.notification == StopNotification.SHOWN }.notification)
    }

    @Test
    fun `通知发不出来 - 照样能开始`() {
        grants.value = Grants(appOpsStats = false, usageAccess = false, notifications = false)
        val state = history("没给权限") { it.notification == StopNotification.BLOCKED }
        assertTrue(state.setup.canStart)
        viewModel.start()
        assertEquals(1, control.requests.size)
    }

    // ---------------------------------------------------------------- 几个应用共用一个身份

    @Test
    fun `不知道包名的连接 - 身份是几个应用共用的，列出是哪几个；查不到的才是认不出`() {
        install(
            app(chat, 10_002, "Chat", 201),
            app("com.example.suite.mail", 10_077, "Suite Mail", 5),
            app("com.example.suite.calendar", 10_077, "Suite Calendar", 5),
            app("com.example.suite.nolabel", 10_077, "", 5, launcher = false),
        )
        val id = runBlocking {
            val id = captures.start(CaptureScope.All)
            check(
                captures.recordRows(
                    id,
                    listOf(
                        row(chat, "example.com", "192.0.2.10", up = 100, down = 100),
                        row(null, "sync.example.org", "192.0.2.50", up = 30, down = 300, uid = 10_077),
                        row(null, null, "198.51.100.50", up = 5, down = 5, uid = 10_077),
                        // 只有一个应用用的身份、和应用列表里没有的身份: 认不出。
                        row(null, "one.example.net", "192.0.2.60", up = 1, down = 1, uid = 10_002),
                        row(null, null, "203.0.113.53", up = 2, down = 2, port = 53, uid = 1_051),
                    ),
                ),
            )
            check(captures.end(id))
            id
        }
        viewModel.showSession(id)
        val state = session("结果") { it.sessionId == id && !it.loading && it.apps.size == 3 && it.apps[0].name == "Chat" }
        assertEquals(listOf(chat, null, null), state.apps.map { it.packageName })
        assertEquals(listOf(false, true, false), state.apps.map { it.shared })
        assertEquals(listOf(false, false, true), state.apps.map { it.group.unknown })

        val shared = state.apps[1]
        assertEquals("按名称排，没有名称的写包名", listOf("com.example.suite.nolabel", "Suite Calendar", "Suite Mail"), shared.sharedNames)
        assertEquals(10_077, shared.group.sharedUid)
        assertNull(shared.name)
        assertEquals(listOf("sync.example.org"), shared.group.hosts.map { it.name })
        assertEquals(listOf("198.51.100.50"), shared.group.addresses.map { it.name })
        assertEquals(SessionExpansion.sharedKey(10_077), shared.key)

        val unknown = state.apps[2]
        assertEquals(emptyList<String>(), unknown.sharedNames)
        assertEquals(SessionExpansion.UNKNOWN_APP, unknown.key)
        assertEquals(listOf("one.example.net"), unknown.group.hosts.map { it.name })
        // 一条都没丢。
        assertEquals(state.session?.traffic?.bytes, state.apps.sumOf { it.group.traffic.bytes })
        assertFalse(state.live)
    }

    @Test
    fun `看正在抓的那一次的结果 - 标成还在进行；停了以后不是`() {
        val (first, second) = seed()
        viewModel.showSession(second)
        // 没有在抓: 没有结束时间的是被打断的，不是还在进行。
        assertFalse(session("第二次") { it.sessionId == second && it.session != null }.live)

        running(sessionId = second)
        assertTrue(session("还在进行") { it.sessionId == second && it.live }.live)

        // 正在抓的时候看以前的一次: 它不是还在进行。
        viewModel.showSession(first)
        assertFalse(session("第一次") { it.sessionId == first && it.session != null }.live)

        viewModel.showSession(second)
        runBlocking { check(captures.end(second)) }
        control.current.value = CaptureState.Stopped(StopReason.USER, second)
        assertFalse(session("停了") { it.sessionId == second && !it.live && it.session?.durationMs != null }.live)
    }

    // ---------------------------------------------------------------- 开得比保留期还久

    @Test
    fun `开得比保留期还久的抓包 - 带出现在选的保留期；没超过的不带；改了保留期跟着变`() {
        val (first, _) = seed()
        viewModel.showSession(first)
        assertNull("20 分钟的", session("第一次") { it.sessionId == first && it.session != null }.pastRetention)

        // 一次开了 31 天才停的。
        val long = runBlocking {
            val id = captures.start(CaptureScope.All)
            now += 31 * day
            check(captures.end(id))
            id
        }
        viewModel.showSession(long)
        assertNull("保留 90 天", session("31 天的那一次") { it.sessionId == long && it.session != null }.pastRetention)

        retention.value = RetentionPeriod.DAYS_30
        assertEquals(RetentionPeriod.DAYS_30, session("改成保留 30 天") { it.sessionId == long && it.pastRetention != null }.pastRetention)
        // 结束了的只看它自己有多长: 又过了很久也一样。
        now += 400 * day
        retention.value = RetentionPeriod.DAYS_365
        assertNull(session("改成保留 365 天") { it.sessionId == long && it.pastRetention == null }.pastRetention)
        retention.value = RetentionPeriod.DAYS_30
        assertEquals(RetentionPeriod.DAYS_30, session("再改回 30 天") { it.sessionId == long && it.pastRetention != null }.pastRetention)
    }

    @Test
    fun `还在进行的抓包 - 算到现在；正好等于保留期时不带，超过了才带`() {
        retention.value = RetentionPeriod.DAYS_30
        val id = runBlocking { captures.start(CaptureScope.All) }
        running(sessionId = id, endsAt = null)
        viewModel.showSession(id)
        assertNull(session("刚开始") { it.sessionId == id && it.live }.pastRetention)

        now += 30 * day
        runBlocking { check(captures.recordRows(id, listOf(row(chat, "example.com", "192.0.2.10", up = 1, down = 1)))) }
        assertNull("正好 30 天", session("记到了一条") { it.sessionId == id && it.session?.traffic?.bytes == 2L }.pastRetention)

        now += 1
        runBlocking { check(captures.recordRows(id, listOf(row(chat, "example.com", "192.0.2.10", up = 1, down = 1, count = 0)))) }
        val state = session("又记到一点") { it.sessionId == id && it.session?.traffic?.bytes == 4L }
        assertEquals(RetentionPeriod.DAYS_30, state.pastRetention)
        assertTrue(state.live)
    }

    // ---------------------------------------------------------------- 全部应用，除了选中的

    @Test
    fun `全部应用除了选中的 - 两份清单各记各的，来回切范围都不丢；全部取消只清现在这一份`() {
        install(app(chat, 10_002, "Chat", 201), app(maps, 10_001, "Maps", 420))
        viewModel.toggleApp(chat)
        val _ = history("只抓聊天") { it.setup.mode == ScopeMode.ONLY && it.setup.selectedNames == listOf("Chat") }

        viewModel.setScopeMode(ScopeMode.EXCEPT)
        val empty = history("除了选中的，还没选") { it.setup.mode == ScopeMode.EXCEPT }
        assertTrue(empty.setup.excluding)
        assertEquals("要抓的那一份不带过来", 0, empty.setup.selected)
        assertEquals(emptyList<String>(), empty.setup.selectedNames)

        viewModel.toggleApp(maps)
        val except = history("不抓地图") { it.setup.selectedNames == listOf("Maps") }
        assertEquals("在挑不抓的，范围不会被改成只抓选中的", ScopeMode.EXCEPT, except.setup.mode)
        assertEquals(1, except.setup.selected)
        val excluding = picker("挑不抓的") { it.excluding && it.selected == 1 }
        assertEquals(mapOf(chat to false, maps to true), excluding.apps.associate { it.packageName to it.selected })

        viewModel.setScopeMode(ScopeMode.ONLY)
        assertEquals(listOf("Chat"), history("切回只抓选中的") { it.setup.mode == ScopeMode.ONLY }.setup.selectedNames)
        val including = picker("挑要抓的") { !it.excluding && it.selected == 1 }
        assertEquals(mapOf(chat to true, maps to false), including.apps.associate { it.packageName to it.selected })

        viewModel.setScopeMode(ScopeMode.ALL)
        viewModel.setScopeMode(ScopeMode.EXCEPT)
        assertEquals(listOf("Maps"), history("再切回除了选中的") { it.setup.mode == ScopeMode.EXCEPT }.setup.selectedNames)

        viewModel.clearSelection()
        assertEquals(0, history("不抓的清空了") { it.setup.mode == ScopeMode.EXCEPT && it.setup.selected == 0 }.setup.selected)
        viewModel.setScopeMode(ScopeMode.ONLY)
        assertEquals("要抓的那一份没有动", listOf("Chat"), history("只抓选中的") { it.setup.mode == ScopeMode.ONLY }.setup.selectedNames)
    }

    @Test
    fun `全部应用除了选中的、一个都没选 - 不能开始，点了也不会去开始；不会悄悄变成抓全部应用`() {
        install(app(chat, 10_002, "Chat", 201), app(maps, 10_001, "Maps", 420))
        viewModel.setScopeMode(ScopeMode.EXCEPT)
        val state = history("除了选中的") { it.setup.mode == ScopeMode.EXCEPT }
        assertFalse(state.setup.canStart)

        viewModel.start()
        assertEquals(emptyList<CaptureRequest>(), control.requests)
        assertEquals(CapturePhase.Ready, viewModel.page.value.phase)
        assertNull(viewModel.page.value.problem)

        viewModel.toggleApp(chat)
        assertTrue(history("选了一个") { it.setup.selected == 1 }.setup.canStart)
    }

    @Test
    fun `全部应用除了选中的 - 开始时把不抓的交给抓包；正在抓时带着不抓的是谁和它们的名称`() {
        install(app(chat, 10_002, "Chat", 201), app(maps, 10_001, "Maps", 420), app(old, 10_050, "Old", 1))
        viewModel.setScopeMode(ScopeMode.EXCEPT)
        viewModel.toggleApp(maps)
        viewModel.toggleApp(chat)
        val state = history("不抓两个") { it.setup.selected == 2 && it.setup.selectedNames.size == 2 }
        assertTrue(state.setup.canStart)
        assertEquals(listOf("Chat", "Maps"), state.setup.selectedNames)

        viewModel.setDuration(10)
        viewModel.start()
        assertEquals(listOf(CaptureRequest(CaptureScope.AllExcept(setOf(chat, maps)), 10)), control.requests)
        running(sessionId = 3, scope = CaptureScope.AllExcept(setOf(chat, maps)))
        val live = history("正在抓，名称也到了") { it.phase is CapturePhase.Running && it.names.size == 2 }
        val phase = live.phase as CapturePhase.Running
        assertEquals(setOf(chat, maps), phase.excluded)
        assertNull("不是只抓选中的", phase.selected)
        assertEquals(mapOf(chat to "Chat", maps to "Maps"), live.names)
    }

    @Test
    fun `不抓的应用后来卸载了 - 不算在不抓几个里，也不交给抓包；全卸载了就不能开始`() {
        install(app(chat, 10_002, "Chat", 201), app(maps, 10_001, "Maps", 420))
        viewModel.setScopeMode(ScopeMode.EXCEPT)
        viewModel.toggleApp(chat)
        viewModel.toggleApp(maps)
        val _ = history("不抓两个") { it.setup.selected == 2 }

        install(app(maps, 10_001, "Maps", 420))
        assertEquals(listOf("Maps"), history("聊天卸载了") { it.setup.selected == 1 && it.setup.selectedNames.size == 1 }.setup.selectedNames)
        viewModel.start()
        assertEquals(listOf(CaptureRequest(CaptureScope.AllExcept(setOf(maps)), 30)), control.requests)

        control.requests.clear()
        control.current.value = CaptureState.Idle
        install(app(old, 10_050, "Old", 1))
        assertFalse(history("不抓的都卸载了") { it.setup.selected == 0 && it.phase == CapturePhase.Ready }.setup.canStart)
        viewModel.start()
        assertEquals(emptyList<CaptureRequest>(), control.requests)
    }

    @Test
    fun `本应用自己 - 挑不抓的应用时不列它；清单里就算有它也不算数，不会交给抓包；挑要抓的时照常列`() {
        install(app(chat, 10_002, "Chat", 201), app(own, 10_090, "Watchful", 1))
        val including = picker("挑要抓的") { !it.loading && it.total == 2 }
        assertEquals(listOf(chat, own), including.apps.map { it.packageName })

        viewModel.setScopeMode(ScopeMode.EXCEPT)
        val excluding = picker("挑不抓的") { it.excluding && !it.loading }
        assertEquals(listOf(chat), excluding.apps.map { it.packageName })
        assertEquals(1, excluding.total)

        // 页面上点不到它；就算清单里有它，也当没有。
        viewModel.toggleApp(own)
        val only = history("只有它自己") { it.setup.mode == ScopeMode.EXCEPT }
        assertEquals(0, only.setup.selected)
        assertFalse(only.setup.canStart)
        assertEquals(0, viewModel.picker.value.selected)
        viewModel.start()
        assertEquals(emptyList<CaptureRequest>(), control.requests)

        viewModel.toggleApp(chat)
        val _ = history("再加上聊天") { it.setup.selected == 1 }
        viewModel.start()
        assertEquals(listOf(CaptureRequest(CaptureScope.AllExcept(setOf(chat)), 30)), control.requests)
    }

    @Test
    fun `除了几个应用的那一次 - 列表和结果页都带着没有抓的是谁；名称只带查得到的`() {
        install(app(chat, 10_002, "Chat", 201), app(maps, 10_001, "Maps", 420))
        val id = runBlocking {
            val id = captures.start(CaptureScope.AllExcept(setOf(maps, old)))
            check(captures.recordRows(id, listOf(row(chat, "example.com", "192.0.2.10", up = 7, down = 70))))
            now += 5 * minute
            check(captures.end(id))
            id
        }
        val line = history("那一次") { it.sessions.size == 1 && it.names.isNotEmpty() }
        assertEquals(setOf(maps, old), line.sessions.single().excluded)
        assertNull(line.sessions.single().selected)
        assertEquals("已经卸载的不在里面，由界面写包名", mapOf(maps to "Maps"), line.names)

        viewModel.showSession(id)
        val result = session("那一次的结果") { it.sessionId == id && !it.loading && it.names.isNotEmpty() }
        assertEquals(setOf(maps, old), result.session?.excluded)
        assertNull(result.session?.selected)
        assertEquals(mapOf(maps to "Maps"), result.names)
    }

    // ---------------------------------------------------------------- 结果页的排序

    @Test
    fun `排序 - 默认按流量；换成按名称、按连接数，应用跟着换顺序，认不出的一直在最后；换一次抓包看还是它`() {
        val (first, second) = seed()
        viewModel.showSession(first)
        val traffic = session("按流量") { it.sessionId == first && it.apps.size == 4 }
        assertEquals(SessionSort.TRAFFIC, traffic.sort)
        assertEquals(listOf(maps, chat, old, null), traffic.apps.map { it.packageName })

        viewModel.setSessionSort(SessionSort.NAME)
        val name = session("按名称") { it.sort == SessionSort.NAME }
        // 查不到名称的按包名排: Chat、com.example.old、Maps。
        assertEquals(listOf(chat, old, maps, null), name.apps.map { it.packageName })
        assertEquals("只是换了顺序", traffic.apps.toSet(), name.apps.toSet())
        assertEquals(traffic.session, name.session)

        viewModel.setSessionSort(SessionSort.CONNECTIONS)
        val connections = session("按连接数") { it.sort == SessionSort.CONNECTIONS }
        // 聊天 4 次；地图和查不到名称的各 1 次，按包名分先后。
        assertEquals(listOf(chat, maps, old, null), connections.apps.map { it.packageName })
        assertEquals(listOf(4L, 1L, 1L, 1L), connections.apps.map { it.group.traffic.connections })

        viewModel.showSession(second)
        assertEquals(SessionSort.CONNECTIONS, session("第二次") { it.sessionId == second && !it.loading }.sort)
        viewModel.showSession(first)
        assertEquals(listOf(chat, maps, old, null), session("回到第一次") { it.sessionId == first && it.apps.size == 4 }.apps.map { it.packageName })
    }

    @Test
    fun `按名称排 - 用给的排序规则比名称；应用改了名称顺序跟着变`() {
        val reversed = CaptureViewModel(
            captures, repository, control, grants,
            retention = retention, collation = { String.CASE_INSENSITIVE_ORDER.reversed() },
            clock = { now }, zone = { zone }, started = SharingStarted.Eagerly,
        )
        stepped += reversed
        val (first, _) = seed()
        reversed.setSessionSort(SessionSort.NAME)
        reversed.showSession(first)
        val state = await("倒着排", { reversed.session.value }) { it.sessionId == first && it.apps.size == 4 }
        assertEquals(listOf(maps, old, chat, null), state.apps.map { it.packageName })

        // 地图改名叫 Atlas: 排到最后（倒着排）。
        install(app(chat, 10_002, "Chat", 201), app(maps, 10_001, "Atlas", 420))
        val renamed = await("改名以后", { reversed.session.value }) { it.apps.firstOrNull()?.packageName == old }
        assertEquals(listOf(old, chat, maps, null), renamed.apps.map { it.packageName })
    }

    @Test
    fun `按名称排的默认规则 - 不分大小写，带重音的字母和不带的排在一起，不排到 z 后面`() {
        val order = CaptureViewModel.localCollation()
        assertEquals(0, order.compare("chat", "Chat"))
        assertEquals(listOf("apple", "Banana", "cherry"), listOf("cherry", "Banana", "apple").sortedWith(order))
        assertTrue("Éclair 在 zebra 前面", order.compare("Éclair", "zebra") < 0)
        assertTrue("按字符编码比的话是反的", String.CASE_INSENSITIVE_ORDER.compare("Éclair", "zebra") > 0)
    }

    // ---------------------------------------------------------------- 刷新和上次更新

    @Test
    fun `正在抓的这一次 - 可以刷新；刷新就是让抓包马上写库，写完的时刻带到结果页和抓包页`() {
        val (_, second) = seed()
        viewModel.showSession(second)
        running(sessionId = second)
        val before = session("正在抓") { it.sessionId == second && it.refreshable }
        assertNull("还没有写过", before.lastWrittenAt)
        assertEquals(0, before.refreshes)
        assertNull((history("正在抓") { it.phase is CapturePhase.Running }.phase as CapturePhase.Running).lastWrittenAt)

        control.writtenAt = now + 5_000
        viewModel.refresh()
        val after = session("刷新完了") { it.refreshes == 1 && it.lastWrittenAt != null }
        assertEquals(1, control.writes)
        assertEquals(now + 5_000, after.lastWrittenAt)
        assertTrue(after.refreshable)
        val phase = history("抓包页也有") { (it.phase as? CapturePhase.Running)?.lastWrittenAt != null }.phase as CapturePhase.Running
        assertEquals(now + 5_000, phase.lastWrittenAt)
    }

    @Test
    fun `刷新时没有新东西可写 - 照样算做完了一次，时刻不变`() {
        val (_, second) = seed()
        viewModel.showSession(second)
        control.current.value = CaptureState.Running(second, now, now + 30 * minute, CaptureScope.All, lastWrittenAt = now - 9_000)
        val _ = session("正在抓") { it.refreshable && it.lastWrittenAt == now - 9_000 }

        control.writtenAt = null
        viewModel.refresh()
        val first = session("做完一次") { it.refreshes == 1 }
        assertEquals(now - 9_000, first.lastWrittenAt)
        viewModel.refresh()
        assertEquals(now - 9_000, session("做完两次") { it.refreshes == 2 }.lastWrittenAt)
        assertEquals(2, control.writes)
    }

    @Test
    fun `上一次刷新还没做完时再点 - 不另起一次；做完以后只算一次，之后还能再刷新`() {
        val (_, second) = seed()
        viewModel.showSession(second)
        running(sessionId = second)
        val _ = session("正在抓") { it.refreshable }

        val gate = CompletableDeferred<Unit>()
        control.writeGate = gate
        viewModel.refresh()
        viewModel.refresh()
        viewModel.refresh()
        assertEquals(1, control.writes)
        assertEquals("还没做完", 0, viewModel.session.value.refreshes)

        gate.complete(Unit)
        assertEquals(1, session("做完了") { it.refreshes >= 1 }.refreshes)
        assertEquals(1, control.writes)

        control.writeGate = null
        viewModel.refresh()
        assertEquals(2, session("又一次") { it.refreshes >= 2 }.refreshes)
        assertEquals(2, control.writes)
    }

    @Test
    fun `没有在抓时刷新 - 什么都没写，也算做完，页面不会一直转圈`() {
        val (first, _) = seed()
        viewModel.showSession(first)
        val _ = session("第一次") { it.sessionId == first && !it.loading }
        viewModel.refresh()
        val state = session("做完了") { it.refreshes == 1 }
        assertFalse(state.refreshable)
        assertNull(state.lastWrittenAt)
    }

    @Test
    fun `能不能刷新 - 只有正在抓的那一次能；已经结束的、正在抓时看别的一次、正在收尾的都不能，也不带时刻`() {
        val (first, second) = seed()
        viewModel.showSession(second)
        // 没有在抓: 没有结束时间的是被打断的。
        assertFalse(session("第二次") { it.sessionId == second && it.session != null }.refreshable)

        control.current.value = CaptureState.Running(second, now, null, CaptureScope.All, lastWrittenAt = now - 1_000)
        assertEquals(now - 1_000, session("正在抓") { it.refreshable }.lastWrittenAt)

        // 正在抓的时候看以前的一次。
        viewModel.showSession(first)
        val other = session("第一次") { it.sessionId == first && it.session != null }
        assertFalse(other.refreshable)
        assertNull(other.lastWrittenAt)

        // 正在收尾: 还算在进行，但最后一批已经在写了。
        viewModel.showSession(second)
        val _ = session("回到第二次") { it.sessionId == second && it.refreshable }
        control.current.value = CaptureState.Stopping(StopReason.USER, second)
        val stopping = session("正在收尾") { it.sessionId == second && !it.refreshable }
        assertTrue(stopping.live)
        assertNull(stopping.lastWrittenAt)

        runBlocking { check(captures.end(second)) }
        control.current.value = CaptureState.Stopped(StopReason.USER, second)
        val stopped = session("停了") { it.sessionId == second && !it.live }
        assertFalse(stopped.refreshable)
        assertNull(stopped.lastWrittenAt)
    }

    // ---------------------------------------------------------------- 浏览器

    @Test
    fun `浏览器 - 是浏览器的那一组标出来，别的不标；认不出是哪个应用的那一组不会是`() {
        val (first, _) = seed()
        browsers = { setOf(maps, "com.example.absent") }
        viewModel.showSession(first)
        val state = session("知道谁是浏览器了") { it.sessionId == first && it.apps.any { app -> app.browser } }
        assertEquals(mapOf(maps to true, chat to false, old to false, null to false), state.apps.associate { it.packageName to it.browser })
    }

    @Test
    fun `浏览器 - 页面不等它；问到之前谁都不是，问到了再补上；每打开一次结果页问一次`() {
        val (first, second) = seed()
        val asked = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        browsers = {
            asked.incrementAndGet()
            gate.await()
            setOf(chat)
        }
        viewModel.showSession(first)
        val early = session("记录先到") { it.sessionId == first && it.apps.size == 4 }
        assertEquals(listOf(false, false, false, false), early.apps.map { it.browser })

        gate.complete(Unit)
        val late = session("问到了") { it.apps.any { app -> app.browser } }
        assertEquals(listOf(chat), late.apps.filter { it.browser }.map { it.packageName })
        assertEquals(1, asked.get())

        // 换一种排法不用再问。
        viewModel.setSessionSort(SessionSort.NAME)
        val _ = session("按名称") { it.sort == SessionSort.NAME }
        assertEquals(1, asked.get())

        viewModel.showSession(second)
        val _ = session("第二次") { it.sessionId == second && it.apps.any { app -> app.browser } }
        assertEquals(2, asked.get())
    }

    @Test
    fun `浏览器 - 问不到时谁都不标`() {
        val (first, _) = seed()
        viewModel.showSession(first)
        val state = session("第一次") { it.sessionId == first && it.apps.size == 4 }
        assertEquals(listOf(false, false, false, false), state.apps.map { it.browser })
    }
}
