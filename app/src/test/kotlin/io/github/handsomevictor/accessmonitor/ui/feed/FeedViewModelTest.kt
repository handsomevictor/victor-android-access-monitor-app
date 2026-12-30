package io.github.handsomevictor.accessmonitor.ui.feed

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.Refresher
import io.github.handsomevictor.accessmonitor.core.feed.FeedChange
import io.github.handsomevictor.accessmonitor.core.feed.FeedEntry
import io.github.handsomevictor.accessmonitor.core.feed.FeedKind
import io.github.handsomevictor.accessmonitor.core.feed.FeedVersion
import io.github.handsomevictor.accessmonitor.core.feed.InfoDetail
import io.github.handsomevictor.accessmonitor.core.feed.PermissionShift
import io.github.handsomevictor.accessmonitor.core.feed.SignatureShift
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.data.db.InMemoryDatabase
import io.github.handsomevictor.accessmonitor.data.gateway.FakeAppOpsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeComponentGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeNetStatsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakePackageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeSpecialAccessGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeUsageGateway
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshPipeline
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshTrigger
import io.github.handsomevictor.accessmonitor.data.repo.MonitorRepository
import io.github.handsomevictor.accessmonitor.stopAndWait
import java.time.ZoneId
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
 * 动态页的状态: 变化记录来自数据库，按天分组，按类型和按应用筛选，三种"没有"分得清。
 *
 * 用假网关和内存里的数据库测: 记录是真的刷新比出来的，不是手写进去的。
 */
@RunWith(AndroidJUnit4::class)
class FeedViewModelTest {

    private val hour = 3_600_000L
    private val day = 24 * hour
    private val start = 20_000 * day + 10 * hour
    private var now = start
    private var zone = ZoneId.of("UTC")
    private val packages = FakePackageGateway()
    private val special = FakeSpecialAccessGateway()
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private lateinit var db: InMemoryDatabase
    private lateinit var repository: MonitorRepository
    private lateinit var viewModel: FeedViewModel

    private val p = "android.permission."
    private val maps = "com.example.maps"
    private val chat = "com.example.chat"
    private val notes = "com.example.notes"
    private val old = "com.example.old"

    // 系统核心组件的名字是系统里固定的，不是哪个用户的数据。
    private val systemUi = "com.android.systemui"

    @Before
    fun open() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = InMemoryDatabase(context)
        val pipeline = RefreshPipeline(
            db.database, packages, special, FakeAppOpsGateway(), FakeNetStatsGateway(), FakeUsageGateway(),
            rules = { emptyList() }, clock = { now },
        )
        repository = MonitorRepository(db.database, pipeline, FakeComponentGateway(), clock = { now })
        viewModel = FeedViewModel(repository, Refresher(repository, scope), clock = { now }, zone = { zone }, started = SharingStarted.Eagerly)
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

    private fun app(
        name: String,
        uid: Int,
        label: String,
        version: Long = 1,
        signer: String = "aa11",
        system: Boolean = false,
        granted: List<String> = emptyList(),
    ) = AppState(
        AppRecord(
            name, uid, label, version, "$version.0", isSystem = system, hasLauncher = true, installer = null,
            signingSha256 = setOf(signer), targetSdk = 35, firstInstall = start - 30 * day, lastUpdate = start - 30 * day,
        ),
        granted.associateWith { PermissionState(true, Protection.DANGEROUS) },
    )

    private fun refresh(vararg apps: AppState) {
        packages.result = Reading.Ok(apps.toList())
        runBlocking { repository.refresh(RefreshTrigger.MANUAL) }
    }

    private val mapsApp get() = app(maps, 10_001, "Maps")
    private val chatApp get() = app(chat, 10_002, "chat")
    private val oldApp get() = app(old, 10_004, "Old one", granted = listOf(p + "READ_CONTACTS"))

    /**
     * 三次检查:
     * 1. 第一次只是记下现状（地图、聊天、旧应用），不产生变化。
     * 2. 一天以后: 地图更新了；聊天多了两项权限；装了笔记。
     * 3. 再过一天多: 旧应用卸载了；聊天的签名换了。
     */
    private fun seed() {
        refresh(mapsApp, chatApp, oldApp)
        now = start + day
        val chatGranted = app(chat, 10_002, "chat", granted = listOf(p + "RECORD_AUDIO", p + "CAMERA"))
        refresh(app(maps, 10_001, "Maps", version = 2), chatGranted, oldApp.copy(permissions = emptyMap()), app(notes, 10_003, "Notes"))
        now = start + 2 * day + 3 * hour
        refresh(app(maps, 10_001, "Maps", version = 2), chatGranted.copy(app = chatGranted.app.copy(signingSha256 = setOf("bb22"))), app(notes, 10_003, "Notes"))
    }

    /** 数据库的查询和整理都在后台线程上，结果回到主线程: 等到 [done] 成立为止。 */
    private fun await(what: String, done: (FeedUiState) -> Boolean): FeedUiState {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            val state = viewModel.state.value
            if (done(state)) return state
            Thread.sleep(10)
        }
        throw AssertionError("等不到: $what。现在是 ${viewModel.state.value}")
    }

    private fun seeded(): FeedUiState {
        seed()
        // 变化记录和"还装着哪些应用"是两条查询，先后到。只等记录到齐的话，行上的"已卸载"可能还是上一次检查时的样子。
        return await("三次检查的记录") { state ->
            state.days.size == 2 && state.days[0].rows.size == 2 && state.apps.size == 4 &&
                state.apps.filterNot { it.installed }.map { it.packageName } == listOf(old)
        }
    }

    private fun FeedUiState.rows() = days.flatMap { it.rows }

    @Test
    fun `一开始是加载中`() {
        assertTrue(FeedUiState().loading)
        assertFalse(FeedUiState().filtered)
    }

    @Test
    fun `从来没检查过 - 不在加载了，但也不算没有变化`() {
        val state = await("数据库的第一批结果") { !it.loading }
        assertFalse(state.everRefreshed)
        assertFalse(state.hasRecords)
        assertEquals(emptyList<FeedDayUi>(), state.days)
    }

    @Test
    fun `第一次检查只记下现状 - 检查过了，没有变化`() {
        refresh(mapsApp, chatApp)
        val state = await("第一次检查") { it.everRefreshed }
        assertFalse(state.loading)
        assertFalse(state.hasRecords)
        assertEquals(emptyList<FeedDayUi>(), state.days)
        assertEquals(emptyList<FeedAppUi>(), state.apps)
        assertFalse(state.truncated)
    }

    @Test
    fun `按天分组 - 新的一天在前，一天里新的在前；时间是发现变化的那次检查的时间`() {
        val state = seeded()
        assertTrue(state.everRefreshed && state.hasRecords && !state.loading)
        assertEquals(listOf(20_002L, 20_001L), state.days.map { it.day })
        assertEquals(20_002L, state.today)
        assertTrue(state.days[0].rows.all { it.time == start + 2 * day + 3 * hour })
        assertTrue(state.days[1].rows.all { it.time == start + day })
        for (rows in state.days.map { it.rows }) assertEquals(rows.sortedByDescending { it.id }, rows)
        assertEquals(state.rows().size, state.rows().map { it.id }.toSet().size)
    }

    @Test
    fun `每一行说的是哪个应用、发生了什么`() {
        val rows = seeded().rows()
        fun of(name: String) = rows.filter { it.packageName == name }.map { it.change }.toSet()
        assertEquals(setOf<FeedChange>(FeedChange.Updated(FeedVersion("1.0", 1), FeedVersion("2.0", 2))), of(maps))
        assertEquals(setOf<FeedChange>(FeedChange.Installed(FeedVersion("1.0", 1))), of(notes))
        assertEquals(
            setOf(
                // 同一次检查里新授予的两项权限合成一行。
                FeedChange.Permissions(PermissionShift.REQUESTED_GRANTED, listOf(p + "CAMERA", p + "RECORD_AUDIO")),
                FeedChange.Signature(SignatureShift.REPLACED, setOf("aa11"), setOf("bb22")),
            ),
            of(chat),
        )
        assertEquals(
            setOf(FeedChange.Permissions(PermissionShift.DROPPED, listOf(p + "READ_CONTACTS")), FeedChange.Removed),
            of(old),
        )
        val names = rows.associate { it.packageName to it.appName }
        assertEquals(mapOf(maps to "Maps", chat to "chat", notes to "Notes", old to "Old one"), names)
    }

    @Test
    fun `已经卸载的应用 - 名称从记录里找，每一行都标着不在了；别的应用还在`() {
        val rows = seeded().rows()
        val gone = rows.filter { it.packageName == old }
        assertEquals(2, gone.size)
        assertTrue(gone.all { !it.installed && it.appName == "Old one" })
        assertTrue(rows.filter { it.packageName != old }.all { it.installed })
    }

    @Test
    fun `没有名称的应用用包名`() {
        refresh(mapsApp)
        now = start + hour
        refresh(mapsApp, app(notes, 10_003, ""))
        val state = await("装了一个没有名称的") { it.days.isNotEmpty() }
        assertEquals(listOf(notes), state.rows().map { it.appName })
        assertEquals(listOf(FeedAppUi(notes, notes, installed = true)), state.apps)
    }

    @Test
    fun `换了签名 - 标高；系统核心组件标信息；别的变化不标`() {
        val system = app(systemUi, 1_000, "System UI", system = true)
        refresh(chatApp, system, mapsApp)
        now = start + hour
        refresh(
            chatApp.copy(app = chatApp.app.copy(signingSha256 = setOf("bb22"))),
            system.copy(app = system.app.copy(signingSha256 = setOf("cc33"))),
            // 多了一个签名，原来的还在: 不算换。
            mapsApp.copy(app = mapsApp.app.copy(signingSha256 = setOf("aa11", "dd44"), versionCode = 2)),
        )
        val state = await("三个应用的签名变化") { it.rows().count { row -> row.change is FeedChange.Signature } == 3 }
        val severity = state.rows().filter { it.change is FeedChange.Signature }.associate { it.packageName to it.severity }
        assertEquals(mapOf(chat to Severity.HIGH, systemUi to Severity.INFO, maps to null), severity)
        assertTrue(state.rows().filter { it.change !is FeedChange.Signature }.all { it.severity == null })
    }

    @Test
    fun `新开启的特殊权限 - 带着对应那条提示的级别；系统核心组件标信息；关掉的和没有对应提示的不标`() {
        val system = app(systemUi, 1_000, "System UI", system = true)
        special.result = mapOf(SpecialAccessType.DEVICE_ADMIN to Reading.Ok(setOf(chat)))
        refresh(chatApp, system, mapsApp)
        now = start + hour
        special.result = mapOf(
            SpecialAccessType.ACCESSIBILITY to Reading.Ok(setOf(chat, systemUi)),
            SpecialAccessType.OVERLAY to Reading.Ok(setOf(maps)),
            // 输入法另有条件才会有提示: 这里不标。
            SpecialAccessType.INPUT_METHOD to Reading.Ok(setOf(maps)),
        )
        refresh(chatApp, system, mapsApp)
        val state = await("五条特殊权限的变化") { it.rows().count { row -> row.change is FeedChange.Special } == 5 }
        val levels = state.rows().mapNotNull { row -> (row.change as? FeedChange.Special)?.let { Triple(row.packageName, it.type to it.enabled, row.severity) } }.toSet()
        assertEquals(
            setOf(
                Triple(chat, SpecialAccessType.ACCESSIBILITY to true, Severity.MEDIUM),
                Triple(systemUi, SpecialAccessType.ACCESSIBILITY to true, Severity.INFO),
                Triple(maps, SpecialAccessType.OVERLAY to true, Severity.LOW),
                Triple(maps, SpecialAccessType.INPUT_METHOD to true, null),
                Triple(chat, SpecialAccessType.DEVICE_ADMIN to false, null),
            ),
            levels,
        )
    }

    @Test
    fun `按类型筛选 - 可以同时选几类，显示合起来的；再点一下取消`() {
        val all = seeded().rows()
        viewModel.toggleKind(FeedKind.PERMISSION)
        var state = await("只看权限") { it.kinds == setOf(FeedKind.PERMISSION) }
        assertEquals(all.filter { it.change.kind == FeedKind.PERMISSION }, state.rows())
        assertEquals(2, state.rows().size)
        assertTrue(state.filtered && state.hasRecords)

        viewModel.toggleKind(FeedKind.INSTALL)
        state = await("权限加安装和卸载") { it.kinds == setOf(FeedKind.PERMISSION, FeedKind.INSTALL) }
        assertEquals(all.filter { it.change.kind == FeedKind.PERMISSION || it.change.kind == FeedKind.INSTALL }, state.rows())
        assertEquals(4, state.rows().size)

        viewModel.toggleKind(FeedKind.PERMISSION)
        state = await("只剩安装和卸载") { it.kinds == setOf(FeedKind.INSTALL) }
        assertEquals(setOf(notes, old), state.rows().map { it.packageName }.toSet())

        viewModel.toggleKind(FeedKind.INSTALL)
        state = await("全部回来") { it.kinds.isEmpty() }
        assertEquals(all, state.rows())
        assertFalse(state.filtered)
    }

    @Test
    fun `筛选以后空的那一天不显示`() {
        seeded()
        viewModel.toggleKind(FeedKind.UPDATE)
        val state = await("只看更新") { it.kinds == setOf(FeedKind.UPDATE) }
        assertEquals(listOf(20_001L), state.days.map { it.day })
    }

    @Test
    fun `筛选以后一条都没有 - 记录还在，只是没有符合的`() {
        seeded()
        viewModel.toggleKind(FeedKind.BACKGROUND_ACCESS)
        val state = await("只看后台访问") { it.kinds == setOf(FeedKind.BACKGROUND_ACCESS) }
        assertEquals(emptyList<FeedDayUi>(), state.days)
        assertTrue(state.hasRecords)
        assertTrue(state.filtered)
        assertTrue(state.everRefreshed)
    }

    @Test
    fun `可选的应用 - 记录里出现过的，按名称排，卸载了的也在`() {
        val state = seeded()
        assertEquals(
            listOf(
                FeedAppUi(chat, "chat", installed = true),
                FeedAppUi(maps, "Maps", installed = true),
                FeedAppUi(notes, "Notes", installed = true),
                FeedAppUi(old, "Old one", installed = false),
            ),
            state.apps,
        )
    }

    @Test
    fun `选择要看的应用 - 只有它的记录；可以再和类型一起筛；清除以后全部回来`() {
        val all = seeded().rows()
        viewModel.selectApp(chat)
        var state = await("只看聊天") { it.app?.packageName == chat && it.rows().size == 2 }
        assertEquals(FeedAppUi(chat, "chat", installed = true), state.app)
        assertEquals(all.filter { it.packageName == chat }, state.rows())
        assertTrue(state.filtered)
        assertEquals("可选的应用不跟着筛选变", 4, state.apps.size)

        viewModel.toggleKind(FeedKind.SIGNATURE)
        state = await("聊天的签名变化") { it.kinds == setOf(FeedKind.SIGNATURE) }
        assertEquals(listOf(chat), state.rows().map { it.packageName })
        assertTrue(state.rows().single().change is FeedChange.Signature)

        viewModel.clearFilters()
        state = await("清除筛选") { !it.filtered }
        assertNull(state.app)
        assertEquals(all, state.rows())
    }

    @Test
    fun `只看一个已经卸载的应用`() {
        seeded()
        viewModel.selectApp(old)
        val state = await("只看旧应用") { it.app?.packageName == old && it.rows().size == 2 }
        assertEquals(FeedAppUi(old, "Old one", installed = false), state.app)
        assertTrue(state.rows().all { it.packageName == old && !it.installed })

        viewModel.selectApp(null)
        assertEquals(6, await("看全部") { it.app == null && it.rows().size > 2 }.rows().size)
    }

    @Test
    fun `分到哪一天按手机的时区`() {
        // UTC 的 10 点在东九区是 19 点。3 小时后的那次检查还在同一天，6 小时后的那次在东九区已经是第二天。
        zone = ZoneId.of("Asia/Tokyo")
        refresh(mapsApp)
        now = start + 3 * hour
        refresh(mapsApp, app(notes, 10_003, "Notes"))
        now = start + 6 * hour
        refresh(app(notes, 10_003, "Notes"))
        val state = await("两次变化") { it.rows().size == 2 }
        assertEquals(listOf(20_001L, 20_000L), state.days.map { it.day })
        assertEquals(20_001L, state.today)
    }

    @Test
    fun `读不到已装的应用要说出来，带着原因；读到了就不说`() {
        refresh(mapsApp)
        assertNull(await("第一次检查") { it.everRefreshed }.unreadable)
        packages.result = Reading.Unavailable(Reading.Reason.FAILED, "SecurityException")
        runBlocking { repository.refresh(RefreshTrigger.MANUAL) }
        val state = await("读不到") { it.unreadable != null }
        assertEquals(Reading.Reason.FAILED, state.unreadable)
        // 读不到不等于卸载了: 不会凭空多出"已卸载"的记录。
        assertEquals(emptyList<FeedDayUi>(), state.days)
    }

    @Test
    fun `手动刷新 - 新的变化出现在最上面`() {
        refresh(mapsApp)
        await("第一次检查") { it.everRefreshed }
        now = start + hour
        packages.result = Reading.Ok(listOf(mapsApp, app(notes, 10_003, "Notes")))
        viewModel.refresh()
        val state = await("刷新以后的记录") { it.days.isNotEmpty() && !it.refreshing }
        assertEquals(listOf(notes), state.rows().map { it.packageName })
        assertFalse(state.refreshFailed)
    }

    @Test
    fun `记录比一次读的上限多 - 只留最近的，并且说出来；没超过就不说`() {
        val many = (0 until FeedViewModel.LIMIT + 20).map { "com.example.permission.P$it" }
        refresh(mapsApp)
        now = start + hour
        // 正好等于上限: 没有更早的被省掉。
        refresh(app(maps, 10_001, "Maps", granted = many.take(FeedViewModel.LIMIT)))
        var state = await("上限那么多条") { it.hasRecords }
        assertFalse(state.truncated)
        assertEquals(FeedViewModel.LIMIT, (state.rows().single().change as FeedChange.Permissions).permissions.size)

        now = start + 2 * hour
        refresh(app(maps, 10_001, "Maps", granted = many))
        state = await("超过上限") { it.truncated }
        assertEquals(FeedViewModel.LIMIT, state.rows().sumOf { (it.change as FeedChange.Permissions).permissions.size })

        // 只看这一个应用时，读的是它自己的记录，上限一样。
        viewModel.selectApp(maps)
        state = await("只看地图") { it.app?.packageName == maps }
        assertTrue(state.truncated)
    }

    @Test
    fun `安装来源变了的那一行 - 带上新来源那个应用的名称；查不到、名称是空的、不是这种变化时没有`() {
        val store = "com.example.store"
        val storeApp = app(store, 10_009, "Example Store").app
        val mapsRecord = mapsApp.app
        val entry = FeedEntry(1, start, maps, FeedChange.Info(listOf(InfoDetail.Installer(store))))
        val installed = mapOf(maps to mapsRecord, store to storeApp)
        assertEquals("Example Store", feedRow(entry, installed, emptyMap()).installerLabel)
        // 商店已经卸载了: 名称从记录里出现过的应用里找。
        assertEquals("Example Store", feedRow(entry, mapOf(maps to mapsRecord), mapOf(store to storeApp)).installerLabel)
        // 哪里都查不到，或者它没有名称: 没有，页面上写包名。
        assertNull(feedRow(entry, mapOf(maps to mapsRecord), emptyMap()).installerLabel)
        assertNull(feedRow(entry, installed + (store to storeApp.copy(label = " ")), emptyMap()).installerLabel)
        // 别的变化、安装来源没有了的那一种: 没有。
        assertNull(feedRow(FeedEntry(2, start, maps, FeedChange.Removed), installed, emptyMap()).installerLabel)
        assertNull(feedRow(FeedEntry(3, start, maps, FeedChange.Info(listOf(InfoDetail.Installer(null)))), installed, emptyMap()).installerLabel)
    }
}
