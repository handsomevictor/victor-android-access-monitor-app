package io.github.handsomevictor.accessmonitor.ui.capture

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.capture.Traffic
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.net.CaptureScope
import io.github.handsomevictor.accessmonitor.core.net.FlowProtocol
import io.github.handsomevictor.accessmonitor.core.net.HostSource
import io.github.handsomevictor.accessmonitor.core.net.IpAddress
import io.github.handsomevictor.accessmonitor.core.net.MergedFlow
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
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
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
 * 抓包页和抓包结果页的状态: 记录来自数据库，整理成一次一次的抓包、按应用分组的结果。
 *
 * 用内存里的数据库和真的 [CaptureRepository] 测: 记录是照正常的写法存进去的，不是手写的状态。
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

    private val chat = "com.example.chat"
    private val maps = "com.example.maps"
    private val old = "com.example.old"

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
        viewModel = CaptureViewModel(captures, repository, clock = { now }, zone = { zone }, started = SharingStarted.Eagerly)
        // 页面在的时候一直有人订阅；这里模拟它。
        scope.launch(Dispatchers.Main) { viewModel.history.collect { } }
        scope.launch(Dispatchers.Main) { viewModel.session.collect { } }
    }

    @After
    fun close() {
        // 先等协程都停了再关数据库，见 stopAndWait 的说明。
        viewModel.stopAndWait()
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

    private fun history(what: String, done: (CaptureUiState) -> Boolean) = await(what, { viewModel.history.value }, done)

    private fun session(what: String, done: (SessionUiState) -> Boolean) = await(what, { viewModel.session.value }, done)

    private fun app(name: String, uid: Int, label: String, version: Long) = AppState(
        AppRecord(name, uid, label, version, "1", isSystem = false, hasLauncher = true, installer = null, signingSha256 = setOf("aa11"), targetSdk = 35, firstInstall = 1, lastUpdate = 1),
        emptyMap(),
    )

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
        assertEquals(1, unfinished.selectedApps)
        assertEquals(1, unfinished.apps)
        assertEquals(1, unfinished.hosts)
        assertEquals(Traffic(connections = 1, bytesUp = 7, bytesDown = 70), unfinished.traffic)

        val finished = state.sessions[1]
        assertEquals(20 * minute, finished.durationMs)
        assertNull("抓的是全部应用", finished.selectedApps)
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
}
