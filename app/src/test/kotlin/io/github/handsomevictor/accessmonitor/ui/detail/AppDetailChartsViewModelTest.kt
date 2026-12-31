package io.github.handsomevictor.accessmonitor.ui.detail

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.chart.ChartRange
import io.github.handsomevictor.accessmonitor.core.chart.Timeline
import io.github.handsomevictor.accessmonitor.core.chart.TrafficSplit
import io.github.handsomevictor.accessmonitor.core.chart.UsageTotals
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.UsageDay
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

/**
 * 详情页三张图的状态: 正在加载、没授权、读不到（带原因）、读到了但是没有、有数据；换范围；共用 UID。
 * 用假网关和内存里的数据库测。
 */
@RunWith(AndroidJUnit4::class)
class AppDetailChartsViewModelTest {

    private val hour = 3_600_000L
    private val day = 24 * hour

    /** 第 20000 天（UTC）的 10 点。 */
    private val today = 20_000 * day
    private var now = today + 10 * hour
    private var zone: ZoneId = ZoneOffset.UTC
    private val packages = FakePackageGateway()
    private val special = FakeSpecialAccessGateway()
    private val appOps = FakeAppOpsGateway()
    private val net = FakeNetStatsGateway()
    private val usage = FakeUsageGateway()
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private lateinit var db: InMemoryDatabase
    private lateinit var repository: MonitorRepository
    private lateinit var captures: CaptureRepository
    private lateinit var viewModel: AppDetailViewModel

    private val chat = "com.example.chat"
    private val maps = "com.example.maps"
    private val helper = "com.example.chat.helper"
    private val chatUid = 10_002
    private val mapsUid = 10_001

    @Before
    fun open() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = InMemoryDatabase(context)
        val pipeline = RefreshPipeline(db.database, packages, special, appOps, net, usage, rules = { emptyList() }, clock = { now })
        repository = MonitorRepository(db.database, pipeline, FakeComponentGateway(), clock = { now })
        captures = CaptureRepository(db.database, clock = { now })
        viewModel = AppDetailViewModel(repository, captures, started = SharingStarted.Eagerly, clock = { now }, zone = { zone })
        scope.launch(Dispatchers.Main) { viewModel.state.collect { } }
        packages.result = Reading.Ok(listOf(app(chat, chatUid), app(maps, mapsUid)))
    }

    @After
    fun close() {
        // 先等协程都停了再关数据库，见 stopAndWait 的说明。
        viewModel.stopAndWait()
        scope.stopAndWait()
        db.close()
    }

    private fun app(name: String, uid: Int) = AppState(
        AppRecord(name, uid, name.substringAfterLast('.'), 7, "1.7", isSystem = false, hasLauncher = true, installer = "com.example.store", signingSha256 = setOf("aa11"), targetSdk = 35, firstInstall = now - 30 * day, lastUpdate = now - day),
        emptyMap(),
    )

    private fun traffic(uid: Int, daysAgo: Int, network: NetworkType = NetworkType.WIFI, foreground: Long = 0, background: Long = 0) =
        NetUsage(uid, today - daysAgo * day, today - (daysAgo - 1) * day, network, rxForeground = foreground, rxBackground = background)

    private fun used(name: String, daysAgo: Int, minutes: Long, serviceMinutes: Long = 0) = UsageDay(
        name,
        today - daysAgo * day,
        today - (daysAgo - 1) * day,
        foregroundMs = minutes * 60_000,
        foregroundServiceMs = serviceMinutes * 60_000,
        lastUsed = today - daysAgo * day + 9 * hour,
    )

    /** 三样都读得到，聊天有访问、有流量、有使用时长。 */
    private fun seed() {
        appOps.result = Reading.Ok(
            mapOf(
                chat to mapOf(
                    OpCatalog.FINE_LOCATION to OpAccess(OpMode.FOREGROUND, lastAccessForeground = now - 30 * hour, lastAccessBackground = now - hour),
                    OpCatalog.CAMERA to OpAccess(OpMode.ALLOWED, lastAccessForeground = now - 10 * day),
                ),
                maps to mapOf(OpCatalog.FINE_LOCATION to OpAccess(OpMode.ALLOWED, lastAccessForeground = now - 2 * hour)),
            ),
        )
        net.result = Reading.Ok(
            listOf(
                traffic(chatUid, 0, foreground = 300, background = 100),
                traffic(chatUid, 0, NetworkType.MOBILE, foreground = 20, background = 5),
                traffic(chatUid, 3, foreground = 1_000, background = 4_000),
                traffic(chatUid, 10, background = 70),
                traffic(mapsUid, 1, foreground = 9_999),
            ),
        )
        usage.result = Reading.Ok(
            listOf(
                used(chat, 0, minutes = 25, serviceMinutes = 40),
                used(chat, 2, minutes = 90),
                used(chat, 12, minutes = 5),
                used(maps, 1, minutes = 7),
            ),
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

    private fun settled(name: String) = await("$name 的三张图") {
        it.packageName == name && !it.loading && it.timeline != SectionUi.Loading && it.traffic != SectionUi.Loading && it.usage != SectionUi.Loading
    }

    private fun <T> SectionUi<T>.content(): T = (this as SectionUi.Ready<T>).content

    // ---------------------------------------------------------------- 四种状态

    @Test
    fun `还没有结果时三张图都是正在加载，三张图默认都看 7 天`() {
        val state = viewModel.state.value
        assertEquals(SectionUi.Loading, state.timeline)
        assertEquals(SectionUi.Loading, state.traffic)
        assertEquals(SectionUi.Loading, state.usage)
        assertEquals(ChartRange.WEEK, state.timelineRange)
        assertEquals(ChartRange.WEEK, state.trafficRange)
        assertEquals(TrafficSplit.GROUND, state.trafficSplit)
        assertEquals(ChartRange.WEEK, state.usageRange)
    }

    @Test
    fun `没授权 - 三张图都是读不到，原因是没有授权，不是空的图`() {
        // 假网关默认就是没授权。
        refresh()
        viewModel.show(chat)
        val state = settled(chat)
        assertEquals(SectionUi.Unreadable(Reading.Reason.NOT_GRANTED), state.timeline)
        assertEquals(SectionUi.Unreadable(Reading.Reason.NOT_GRANTED), state.traffic)
        assertEquals(SectionUi.Unreadable(Reading.Reason.NOT_GRANTED), state.usage)
    }

    @Test
    fun `读不到 - 带着各自的原因`() {
        appOps.result = Reading.Unavailable(Reading.Reason.UNSUPPORTED, "x")
        net.result = Reading.Unavailable(Reading.Reason.FAILED, "x")
        usage.result = Reading.Unavailable(Reading.Reason.UNSUPPORTED, "x")
        refresh()
        viewModel.show(chat)
        val state = settled(chat)
        assertEquals(SectionUi.Unreadable(Reading.Reason.UNSUPPORTED), state.timeline)
        assertEquals(SectionUi.Unreadable(Reading.Reason.FAILED), state.traffic)
        assertEquals(SectionUi.Unreadable(Reading.Reason.UNSUPPORTED), state.usage)
    }

    @Test
    fun `以前读到过、现在读不到 - 不拿以前的数画图`() {
        seed()
        viewModel.show(chat)
        assertFalse(settled(chat).timeline.content().data.isEmpty)
        appOps.result = Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        net.result = Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        usage.result = Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        refresh()
        val state = await("变成读不到") { it.timeline is SectionUi.Unreadable && it.traffic is SectionUi.Unreadable && it.usage is SectionUi.Unreadable }
        assertEquals(SectionUi.Unreadable(Reading.Reason.NOT_GRANTED), state.traffic)
    }

    @Test
    fun `读到了但是这个应用没有 - 是空的内容，不是读不到；有记录的那些天标着有记录`() {
        // 只有地图有访问、流量和使用时长。
        appOps.result = Reading.Ok(mapOf(maps to mapOf(OpCatalog.FINE_LOCATION to OpAccess(OpMode.ALLOWED, lastAccessForeground = now - 2 * hour))))
        net.result = Reading.Ok(listOf(traffic(mapsUid, 1, foreground = 9_999), traffic(mapsUid, 9, foreground = 1)))
        usage.result = Reading.Ok(listOf(used(maps, 1, minutes = 7), used(maps, 20, minutes = 1)))
        refresh()
        viewModel.show(chat)
        val _ = settled(chat)
        // 存档比 7 天长，要看 30 天才看得出哪些天有记录、哪些天没有。
        viewModel.setTrafficRange(ChartRange.MONTH)
        viewModel.setUsageRange(ChartRange.MONTH)
        val state = await("30 天") { state ->
            (state.traffic as? SectionUi.Ready)?.content?.chart?.bars?.size == 30 && (state.usage as? SectionUi.Ready)?.content?.chart?.bars?.size == 30
        }

        assertTrue(state.timeline.content().data.isEmpty)

        val traffic = state.traffic.content()
        assertTrue(traffic.chart.isEmpty)
        assertEquals(0L to 0L, traffic.background to traffic.foreground)
        // 流量的存档从 9 天前开始: 那以后的每一天都"有记录，是 0"，再往前的是"没有记录"。
        assertEquals(30, traffic.chart.bars.size)
        assertEquals(10, traffic.chart.bars.count { it.known })
        assertEquals(today - 9 * day, traffic.recordedSince)

        val usage = state.usage.content()
        assertTrue(usage.chart.isEmpty)
        assertEquals(UsageTotals(daysUsed = 0, foregroundMs = 0, serviceMs = 0, lastUsed = null), usage.totals)
        assertEquals(21, usage.chart.bars.count { it.known })
        assertEquals(today - 20 * day, usage.recordedSince)
    }

    // ---------------------------------------------------------------- 有数据

    @Test
    fun `访问时间线 - 7 天里的访问按类别分行，更早的不在里面`() {
        seed()
        viewModel.show(chat)
        val timeline = settled(chat).timeline.content()
        assertEquals(now + 1, timeline.data.window.end)
        assertEquals(7 * day, timeline.data.window.span)
        // 10 天前的相机不在 7 天里。
        assertEquals(listOf(DataCategory.LOCATION), timeline.data.rows.map { it.category })
        val marks = timeline.data.rows.single().marks
        assertEquals(listOf(now - 30 * hour to Timeline.FOREGROUND, now - hour to Timeline.BACKGROUND), marks.map { it.time to it.series })
        assertTrue(timeline.data.inferred)
        // 访问记录从这一次检查才开始连续读到。
        assertEquals(now, timeline.recordedSince)
    }

    @Test
    fun `访问时间线 - 换成 30 天、24 小时`() {
        seed()
        viewModel.show(chat)
        val _ = settled(chat)

        viewModel.setTimelineRange(ChartRange.MONTH)
        val month = await("30 天") { it.timelineRange == ChartRange.MONTH && (it.timeline as? SectionUi.Ready)?.content?.data?.window?.span == 30 * day }
        assertEquals(listOf(DataCategory.LOCATION, DataCategory.CAMERA), month.timeline.content().data.rows.map { it.category })

        viewModel.setTimelineRange(ChartRange.DAY)
        val dayOnly = await("24 小时") { (it.timeline as? SectionUi.Ready)?.content?.data?.window?.span == day }
        assertEquals(ChartRange.DAY, dayOnly.timelineRange)
        assertEquals(listOf(now - hour), dayOnly.timeline.content().data.rows.single().marks.map { it.time })
    }

    @Test
    fun `访问时间线 - 之后新记下的访问会出现`() {
        seed()
        viewModel.show(chat)
        val _ = settled(chat)
        now += 3 * hour
        appOps.result = Reading.Ok(
            mapOf(chat to mapOf(OpCatalog.FINE_LOCATION to OpAccess(OpMode.FOREGROUND, lastAccessForeground = now - 30 * hour - 3 * hour, lastAccessBackground = now - hour))),
        )
        refresh()
        val state = await("新的访问") { state -> (state.timeline as? SectionUi.Ready)?.content?.data?.rows?.any { it.marks.size == 3 } == true }
        assertEquals(now + 1, state.timeline.content().data.window.end)
    }

    @Test
    fun `流量 - 默认 7 天按天，合计按前台后台，存档盖得住整个范围`() {
        seed()
        viewModel.show(chat)
        val traffic = settled(chat).traffic.content()
        assertEquals(7, traffic.chart.bars.size)
        assertEquals(today + day, traffic.chart.window.end)
        assertEquals(listOf(105L, 320L), traffic.chart.bars.last().values)
        assertEquals(listOf(4_000L, 1_000L), traffic.chart.bars[3].values)
        // 10 天前的那 70 字节不在 7 天里。
        assertEquals(4_105L, traffic.background)
        assertEquals(1_320L, traffic.foreground)
        assertEquals(5_425L, traffic.total)
        assertNull(traffic.recordedSince)
        assertTrue(traffic.chart.bars.all { it.known })
    }

    /** 流量换成看 30 天，等到 30 根柱都到了。 */
    private fun monthTraffic(): AppDetailUiState {
        viewModel.setTrafficRange(ChartRange.MONTH)
        return await("30 天的流量") { it.trafficRange == ChartRange.MONTH && (it.traffic as? SectionUi.Ready)?.content?.chart?.bars?.size == 30 }
    }

    @Test
    fun `流量 - 换成 30 天，合计按前台后台；手机只补得回最近 14 天`() {
        seed()
        viewModel.show(chat)
        val _ = settled(chat)
        val traffic = monthTraffic().traffic.content()
        assertEquals(30, traffic.chart.bars.size)
        assertEquals(today + day, traffic.chart.window.end)
        assertEquals(listOf(105L, 320L), traffic.chart.bars.last().values)
        assertEquals(listOf(4_000L, 1_000L), traffic.chart.bars[26].values)
        assertEquals(4_175L, traffic.background)
        assertEquals(1_320L, traffic.foreground)
        assertEquals(5_495L, traffic.total)
        assertEquals(0, traffic.others)
        // 存档从 10 天前开始（更早的没读到任何流量）。
        assertEquals(today - 10 * day, traffic.recordedSince)
        assertEquals(11, traffic.chart.bars.count { it.known })
        // 手机的时区就是 UTC: 流量的一天就是通常说的一天，不用解释。
        assertNull(traffic.dayBoundary)
    }

    @Test
    fun `流量 - 换成按网络分，合计还是按前台后台；从 30 天换回 7 天`() {
        seed()
        viewModel.show(chat)
        val _ = settled(chat)
        val _ = monthTraffic()

        viewModel.setTrafficSplit(TrafficSplit.NETWORK)
        val network = await("按网络") { it.trafficSplit == TrafficSplit.NETWORK && (it.traffic as? SectionUi.Ready)?.content?.chart?.bars?.last()?.values == listOf(25L, 400L) }
        assertEquals(4_175L to 1_320L, network.traffic.content().background to network.traffic.content().foreground)
        assertEquals(5_495L, network.traffic.content().total)

        viewModel.setTrafficRange(ChartRange.WEEK)
        val week = await("7 天") { it.trafficRange == ChartRange.WEEK && (it.traffic as? SectionUi.Ready)?.content?.chart?.bars?.size == 7 }
        // 10 天前的那 70 字节不在 7 天里；存档盖得住整个范围，不用说明。
        assertEquals(5_425L, week.traffic.content().total)
        assertNull(week.traffic.content().recordedSince)
        assertTrue(week.traffic.content().chart.bars.all { it.known })
    }

    @Test
    fun `流量 - 手机不在 UTC 时区时，带上一天从什么时候开始`() {
        zone = ZoneId.of("Asia/Shanghai")
        seed()
        viewModel.show(chat)
        val traffic = settled(chat).traffic.content()
        assertEquals(today - 6 * day, traffic.dayBoundary)
    }

    @Test
    fun `流量 - 几个应用共用一个 UID 时是它们的合计，并且说还有几个`() {
        packages.result = Reading.Ok(listOf(app(chat, chatUid), app(helper, chatUid), app(maps, mapsUid)))
        seed()
        viewModel.show(chat)
        val traffic = settled(chat).traffic.content()
        assertEquals(1, traffic.others)
        assertEquals(5_425L, traffic.total)
        // 从另一个应用进来看，是同一组数。
        viewModel.show(helper)
        val other = settled(helper).traffic.content()
        assertEquals(1, other.others)
        assertEquals(5_425L, other.total)
    }

    @Test
    fun `使用时长 - 换成 30 天按天，合计有几天打开过、一共多久、前台服务多久、最近一次打开`() {
        seed()
        viewModel.show(chat)
        val _ = settled(chat)
        viewModel.setUsageRange(ChartRange.MONTH)
        val usage = await("30 天") { it.usageRange == ChartRange.MONTH && (it.usage as? SectionUi.Ready)?.content?.chart?.bars?.size == 30 }.usage.content()
        assertEquals(30, usage.chart.bars.size)
        assertEquals(25 * 60_000L, usage.chart.bars.last().total)
        assertEquals(90 * 60_000L, usage.chart.bars[27].total)
        assertEquals(UsageTotals(daysUsed = 3, foregroundMs = 120 * 60_000L, serviceMs = 40 * 60_000L, lastUsed = today + 9 * hour), usage.totals)
        // 存档里最早的是 12 天前的。
        assertEquals(today - 12 * day, usage.recordedSince)
        assertEquals(13, usage.chart.bars.count { it.known })
    }

    @Test
    fun `使用时长 - 默认 7 天`() {
        seed()
        viewModel.show(chat)
        val week = await("7 天") { it.usageRange == ChartRange.WEEK && (it.usage as? SectionUi.Ready)?.content?.chart?.bars?.size == 7 }
        assertEquals(UsageTotals(daysUsed = 2, foregroundMs = 115 * 60_000L, serviceMs = 40 * 60_000L, lastUsed = today + 9 * hour), week.usage.content().totals)
        assertNull(week.usage.content().recordedSince)
    }

    // ---------------------------------------------------------------- 换 App、重新订阅

    @Test
    fun `换去看别的 App - 范围回到默认，图是那个 App 的`() {
        seed()
        viewModel.show(chat)
        val _ = settled(chat)
        viewModel.setTimelineRange(ChartRange.DAY)
        viewModel.setTrafficRange(ChartRange.MONTH)
        viewModel.setTrafficSplit(TrafficSplit.NETWORK)
        viewModel.setUsageRange(ChartRange.MONTH)
        val _ = await("换了范围") { it.timelineRange == ChartRange.DAY && it.usageRange == ChartRange.MONTH }

        viewModel.show(maps)
        val state = await("地图") { it.packageName == maps && (it.traffic as? SectionUi.Ready)?.content?.total == 9_999L && it.usage is SectionUi.Ready }
        assertEquals(ChartRange.WEEK, state.timelineRange)
        assertEquals(ChartRange.WEEK, state.trafficRange)
        assertEquals(TrafficSplit.GROUND, state.trafficSplit)
        assertEquals(ChartRange.WEEK, state.usageRange)
        assertEquals(7 * 60_000L, state.usage.content().totals.foregroundMs)
    }

    @Test
    fun `离开页面再回来（重新订阅）- 三张图不会先变回正在加载`() {
        seed()
        // 没人订阅就立刻停: 模拟"离开超过 5 秒"。
        val model = AppDetailViewModel(repository, captures, started = SharingStarted.WhileSubscribed(0), clock = { now }, zone = { zone })
        val first = scope.launch(Dispatchers.Main) { model.state.collect { } }
        model.show(chat)
        val deadline = System.currentTimeMillis() + 10_000
        while (model.state.value.let { it.packageName != chat || it.timeline !is SectionUi.Ready || it.traffic !is SectionUi.Ready || it.usage !is SectionUi.Ready }) {
            if (System.currentTimeMillis() > deadline) throw AssertionError("等不到三张图。现在是 ${model.state.value}")
            spinMain(10)
        }
        first.cancel()
        spinMain(300)

        val seen = java.util.concurrent.CopyOnWriteArrayList<AppDetailUiState>()
        val second = scope.launch(Dispatchers.Main) { model.state.collect { seen += it } }
        spinMain(500)
        second.cancel()
        assertTrue("回来以后应该收到过内容", seen.isNotEmpty())
        assertEquals(
            "回来以后不应该出现正在加载",
            emptyList<AppDetailUiState>(),
            seen.filter { it.timeline == SectionUi.Loading || it.traffic == SectionUi.Loading || it.usage == SectionUi.Loading },
        )
        model.stopAndWait()
    }

    /** 处理主线程上的消息大约 [millis] 毫秒，每毫秒看一次。按次数数，不看时钟: 测试里的系统时钟是模拟的。 */
    private fun spinMain(millis: Int) {
        repeat(millis) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }
}
