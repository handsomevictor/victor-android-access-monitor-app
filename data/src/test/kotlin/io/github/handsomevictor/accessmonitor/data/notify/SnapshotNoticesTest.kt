package io.github.handsomevictor.accessmonitor.data.notify

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.catalog.PackageCatalog
import io.github.handsomevictor.accessmonitor.core.feed.FeedChange
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.model.UsageDay
import io.github.handsomevictor.accessmonitor.core.notify.NoticeItem
import io.github.handsomevictor.accessmonitor.core.notify.NoticeKind
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.DAY
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.HOUR
import io.github.handsomevictor.accessmonitor.data.db.MonitorDatabase
import io.github.handsomevictor.accessmonitor.data.db.TrustEntity
import io.github.handsomevictor.accessmonitor.data.gateway.FakeAppOpsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeNetStatsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakePackageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeSpecialAccessGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeUsageGateway
import io.github.handsomevictor.accessmonitor.data.job.SnapshotReport
import io.github.handsomevictor.accessmonitor.data.job.SnapshotRunner
import io.github.handsomevictor.accessmonitor.data.job.SnapshotWork
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshOutcome
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshPipeline
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshTrigger
import io.github.handsomevictor.accessmonitor.data.refresh.RetentionCleaner
import io.github.handsomevictor.accessmonitor.data.settings.UserSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 定时快照跑完以后顺带发通知: 用假网关、内存里的数据库和一个只记账的"发通知的那一头"测。 */
@RunWith(AndroidJUnit4::class)
class SnapshotNoticesTest {

    private lateinit var db: MonitorDatabase
    private val packages = FakePackageGateway()
    private val special = FakeSpecialAccessGateway()
    private val appOps = FakeAppOpsGateway(Reading.Ok(emptyMap()))
    private val usage = FakeUsageGateway()
    private val store = InMemoryNoticeStore()
    private var settings = UserSettings()
    private val poster = RecordingPoster()

    private var now = 100 * DAY + 10 * HOUR
    private val camera = "android.permission.CAMERA"
    private val a = "com.example.a"
    private val b = "com.example.b"

    /** 只记账，不碰系统。 */
    private class RecordingPoster : NoticePoster {
        var ready = true
        var accept = true
        var asked = 0
        val posted = ArrayList<PlannedNotice>()

        override fun ready(): Boolean {
            asked++
            return ready
        }

        override fun post(planned: PlannedNotice): Boolean {
            if (accept) posted += planned
            return accept
        }
    }

    @Before
    fun open() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MonitorDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun close() {
        db.close()
    }

    private val pipeline by lazy {
        RefreshPipeline(db, packages, special, appOps, FakeNetStatsGateway(), usage, clock = { now }, dispatcher = Dispatchers.Unconfined)
    }

    private val snapshot: SnapshotWork by lazy {
        NotifyingSnapshot(
            SnapshotRunner(pipeline, RetentionCleaner(db) { now }, { RetentionPeriod.DAYS_90 }, Dispatchers.Unconfined),
            SnapshotNoticePlanner(db, store, { settings }, Dispatchers.Unconfined),
            poster,
        )
    }

    private fun app(name: String, label: String = name, system: Boolean = false, permissions: Map<String, Boolean> = emptyMap()) = AppState(
        AppRecord(
            packageName = name,
            uid = 10_000 + name.last().code,
            label = label,
            versionCode = 1,
            versionName = "1",
            isSystem = system,
            hasLauncher = true,
            installer = PackageCatalog.STORE_INSTALLERS.first(),
            signingSha256 = setOf("aa11"),
            targetSdk = 35,
            firstInstall = 1_000,
            lastUpdate = 1_000,
        ),
        permissions.mapValues { PermissionState(it.value, Protection.DANGEROUS) },
    )

    private fun install(vararg apps: AppState) {
        packages.result = Reading.Ok(apps.toList())
    }

    private fun usageUpTo() {
        val launcher = "com.example.launcher"
        val today = Math.floorDiv(now, DAY) * DAY
        usage.result = Reading.Ok(listOf(UsageDay(launcher, today - DAY, today, 1_000, lastUsed = today - HOUR), UsageDay(launcher, today, now, 1_000, lastUsed = now)))
    }

    /** 过 6 小时，再跑一次定时快照。 */
    private fun run(): SnapshotReport = runBlocking {
        now += 6 * HOUR
        usageUpTo()
        snapshot.run().also { check(it.outcome is RefreshOutcome.Done) }
    }

    private fun enable(type: SpecialAccessType, vararg names: String) {
        special.result = mapOf(type to Reading.Ok(names.toSet()))
    }

    // ---------------------------------------------------------------- 发

    @Test
    fun `第一次快照是起点 - 不发；之后新启用了无障碍 - 发一条，带着应用的名字`() {
        install(app(a, label = "Chat"), app(b))
        enable(SpecialAccessType.ACCESSIBILITY, b)
        run()
        assertEquals(0, poster.posted.size)
        assertEquals("没有变化的快照连问都不问", 0, poster.asked)

        enable(SpecialAccessType.ACCESSIBILITY, a, b)
        run()
        val planned = poster.posted.single()
        assertEquals(
            listOf(NoticeItem.Change(a, NoticeKind.SPECIAL_ACCESS, FeedChange.Special(SpecialAccessType.ACCESSIBILITY, enabled = true))),
            planned.notice.items,
        )
        assertEquals(mapOf(a to "Chat"), planned.labels)
        assertEquals(now, planned.time)

        // 下一次快照没有新的事: 不再发。
        run()
        assertEquals(1, poster.posted.size)
    }

    @Test
    fun `权限关着却有访问 - 发一次并记下来；提示消失以后又原样出现 - 不再发`() {
        install(app(a, permissions = mapOf(camera to false)))
        run()
        val deniedSince = now
        appOps.result = Reading.Ok(mapOf(a to mapOf(OpCatalog.CAMERA to OpAccess(OpMode.IGNORED, lastAccessBackground = deniedSince + HOUR))))
        run()
        assertEquals(listOf(NoticeItem.Alert(a, NoticeKind.DENIED_ACCESS, RuleId.R19)), poster.posted.single().notice.items)
        assertEquals(setOf("R19|${deniedSince + HOUR}|$a"), runBlocking { store.notified() })

        // 使用情况读不到一次: 提示消失。再读到: 提示原样回来，但这件事已经通知过了。
        now += 6 * HOUR
        usage.result = Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        runBlocking { snapshot.run() }
        check(db.feedDao().findings().none { it.ruleId == "R19" })
        run()
        check(db.feedDao().findings().any { it.ruleId == "R19" })
        assertEquals(1, poster.posted.size)
    }

    @Test
    fun `几件事 - 还是只发一条`() {
        install(app(a), app(b, permissions = mapOf(camera to false)))
        run()
        install(app(a), app(b, permissions = mapOf(camera to true)))
        enable(SpecialAccessType.DEVICE_ADMIN, a)
        run()
        assertEquals(
            listOf(NoticeKind.SPECIAL_ACCESS to a, NoticeKind.PERMISSION_GRANTED to b),
            poster.posted.single().notice.items.map { it.kind to it.packageName },
        )
    }

    // ---------------------------------------------------------------- 不发

    @Test
    fun `用户关了通知，或者把这一种关了 - 不发`() {
        install(app(a))
        run()
        settings = UserSettings(notificationsEnabled = false)
        enable(SpecialAccessType.ACCESSIBILITY, a)
        run()
        settings = UserSettings(noticeKinds = NoticeKind.entries.toSet() - NoticeKind.SPECIAL_ACCESS)
        enable(SpecialAccessType.INPUT_METHOD, a)
        run()
        settings = UserSettings(noticeKinds = emptySet())
        enable(SpecialAccessType.DEVICE_ADMIN, a)
        run()
        assertEquals(0, poster.posted.size)
        // 开着的那一种照发。
        settings = UserSettings(noticeKinds = setOf(NoticeKind.SPECIAL_ACCESS))
        enable(SpecialAccessType.NOTIFICATION_LISTENER, a)
        run()
        assertEquals(1, poster.posted.size)
    }

    @Test
    fun `系统里没允许通知 - 不发，也不记成通知过`() {
        install(app(a, permissions = mapOf(camera to false)))
        run()
        poster.ready = false
        appOps.result = Reading.Ok(mapOf(a to mapOf(OpCatalog.CAMERA to OpAccess(OpMode.IGNORED, lastAccessBackground = now + HOUR))))
        run()
        check(db.feedDao().findings().any { it.ruleId == "R19" })
        assertEquals(0, poster.posted.size)
        assertEquals(1, poster.asked)
        assertEquals(emptySet<String>(), runBlocking { store.notified() })
    }

    @Test
    fun `交给系统时没发出去 - 不记成通知过`() {
        install(app(a, permissions = mapOf(camera to false)))
        run()
        poster.accept = false
        appOps.result = Reading.Ok(mapOf(a to mapOf(OpCatalog.CAMERA to OpAccess(OpMode.IGNORED, lastAccessBackground = now + HOUR))))
        run()
        assertEquals(emptySet<String>(), runBlocking { store.notified() })
    }

    @Test
    fun `用户信任的、系统核心组件的 - 不发`() {
        val core = PackageCatalog.CORE_COMPONENTS.first()
        check(PackageCatalog.isCoreComponent(core, isSystem = true))
        install(app(a), app(core, system = true))
        run()
        db.feedDao().insertTrust(TrustEntity(a, RuleId.R05.name, now))
        // 数据库里有一条读不懂的信任标记（以后的版本写的）: 不管它。
        db.feedDao().insertTrust(TrustEntity(a, "R99", now))
        enable(SpecialAccessType.ACCESSIBILITY, a, core)
        run()
        assertEquals(0, poster.posted.size)
        assertEquals("有变化: 问过能不能发", 1, poster.asked)
    }

    @Test
    fun `已经有一次刷新在跑 - 这次快照没有刷新，不发`() = runBlocking {
        install(app(a))
        run()
        enable(SpecialAccessType.ACCESSIBILITY, a)
        now += 6 * HOUR
        val report = pipeline.exclusive { snapshot.run() }
        assertEquals(RefreshOutcome.AlreadyRunning, report.outcome)
        assertEquals(0, poster.posted.size)
    }

    @Test
    fun `用户打开应用时的刷新发现的变化 - 不发，下一次定时快照也不补发`() = runBlocking {
        install(app(a))
        run()
        enable(SpecialAccessType.ACCESSIBILITY, a)
        now += HOUR
        assertTrue(pipeline.refresh(RefreshTrigger.OPEN) is RefreshOutcome.Done)
        check(db.feedDao().changesSince(0).size == 1)
        run()
        assertEquals(0, poster.posted.size)
    }

    @Test
    fun `没有要记的记号时不动存下来的记录`() = runBlocking {
        val planner = SnapshotNoticePlanner(db, store, { settings }, Dispatchers.Unconfined)
        store.setNotified(setOf("R19|1|$a"))
        install(app(a))
        run()
        enable(SpecialAccessType.ACCESSIBILITY, a)
        run()
        val planned = poster.posted.single()
        check(planned.notice.keys.isEmpty())
        planner.sent(planned)
        assertEquals(setOf("R19|1|$a"), store.notified())
    }
}
