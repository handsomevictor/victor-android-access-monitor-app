package io.github.handsomevictor.accessmonitor.data.export

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.catalog.PackageCatalog
import io.github.handsomevictor.accessmonitor.core.json.ChangeEventCodec
import io.github.handsomevictor.accessmonitor.core.json.Json
import io.github.handsomevictor.accessmonitor.core.json.JsonValue
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.DAY
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.HOUR
import io.github.handsomevictor.accessmonitor.data.db.CaptureFlowEntity
import io.github.handsomevictor.accessmonitor.data.db.CaptureSessionEntity
import io.github.handsomevictor.accessmonitor.data.db.MonitorDatabase
import io.github.handsomevictor.accessmonitor.data.db.TrustEntity
import io.github.handsomevictor.accessmonitor.data.gateway.FakeAppOpsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeNetStatsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakePackageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeSpecialAccessGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeUsageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.PackageGateway
import io.github.handsomevictor.accessmonitor.data.notify.InMemoryNoticeStore
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshOutcome
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshPipeline
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshResult
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshTrigger
import io.github.handsomevictor.accessmonitor.data.settings.UserSettings
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 导出和清除全部数据: 和刷新互斥，清完以后下一次刷新是新的起点。 */
@RunWith(AndroidJUnit4::class)
class LocalDataTest {

    private lateinit var db: MonitorDatabase
    private val packages = FakePackageGateway()
    private val special = FakeSpecialAccessGateway()
    private val notices = InMemoryNoticeStore()
    private var alsoCleared = 0
    private var now = 100 * DAY + 10 * HOUR

    private val camera = "android.permission.CAMERA"
    private val a = "com.example.a"
    private val b = "com.example.b"

    @Before
    fun open() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MonitorDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun close() {
        db.close()
    }

    private fun pipeline(gateway: PackageGateway = packages) =
        RefreshPipeline(db, gateway, special, FakeAppOpsGateway(Reading.Ok(emptyMap())), FakeNetStatsGateway(Reading.Ok(emptyList())), FakeUsageGateway(Reading.Ok(emptyList())), clock = { now }, dispatcher = Dispatchers.IO)

    private fun local(pipeline: RefreshPipeline) = LocalData(
        db, pipeline, DataExporter(db, "1.0", clock = { now }), notices, settings = { UserSettings(onboardingDone = true) },
        alsoClear = { alsoCleared++ }, dispatcher = Dispatchers.IO,
    )

    private fun app(name: String, permissions: Map<String, Boolean> = emptyMap()) = AppState(
        AppRecord(name, 10_000 + name.last().code, name, 1, "1", false, true, PackageCatalog.STORE_INSTALLERS.first(), setOf("aa11"), 35, 1_000, 1_000),
        permissions.mapValues { PermissionState(it.value, Protection.DANGEROUS) },
    )

    private fun refresh(pipeline: RefreshPipeline): RefreshResult = runBlocking {
        now += HOUR
        (pipeline.refresh(RefreshTrigger.SCHEDULED) as RefreshOutcome.Done).result
    }

    private fun changes(): List<ChangeEvent> = db.feedDao().changesSince(0).map { ChangeEventCodec.decode(it.detailJson) }

    private fun countOf(table: String): Int = db.query("SELECT COUNT(*) FROM `$table`", null).use {
        check(it.moveToFirst())
        it.getInt(0)
    }

    private fun rowsInAllTables(): Int = DataExporter.TABLES.sumOf { countOf(it.name) }

    /** 攒一些数据: 两个应用、一次变化、一条提示、一个信任标记、一条"通知过"、一次抓包和它的一行连接记录。 */
    private fun seed(pipeline: RefreshPipeline) {
        packages.result = Reading.Ok(listOf(app(a, mapOf(camera to false))))
        refresh(pipeline)
        packages.result = Reading.Ok(listOf(app(a, mapOf(camera to true)), app(b)))
        special.result = mapOf(SpecialAccessType.ACCESSIBILITY to Reading.Ok(setOf(a)))
        refresh(pipeline)
        db.feedDao().insertTrust(TrustEntity(a, "R05", now))
        runBlocking { notices.setNotified(setOf("R19|1|$a")) }
        val session = db.captureDao().insertSession(CaptureSessionEntity(startedAt = now, endedAt = null, scope = "*"))
        db.captureDao().insertFlows(
            listOf(
                CaptureFlowEntity(
                    sessionId = session, uid = 10_097, packageName = a, proto = "TCP", dstIp = "192.0.2.10", dstPort = 443,
                    host = "example.com", hostSource = "SNI", bytesUp = 1, bytesDown = 2, firstSeen = now, lastSeen = now, count = 1,
                ),
            ),
        )
        check(changes().any { it is ChangeEvent.Installed })
        check(db.feedDao().findings().isNotEmpty())
        check(countOf("capture_session") == 1 && countOf("capture_flow") == 1)
    }

    // ---------------------------------------------------------------- 清除

    @Test
    fun `清除 - 每一张表都空了，通知过的记录也清了；设置不归它管`() = runBlocking {
        val pipeline = pipeline()
        seed(pipeline)
        check(rowsInAllTables() > 10)

        local(pipeline).clear()
        for (table in DataExporter.TABLES) assertEquals(table.name, 0, countOf(table.name))
        assertNull(db.feedDao().latestSnapshot())
        assertEquals(emptySet<String>(), notices.notified())
        assertEquals(1, alsoCleared)
        assertEquals("抓包的会话也没有了，包括还没结束的那个", 0, db.captureDao().unfinishedSessions().size)

        // 空的时候再清一次也没事。
        local(pipeline).clear()
        assertEquals(0, rowsInAllTables())
    }

    @Test
    fun `清除以后的第一次刷新是新的起点 - 不把所有应用报成新安装，也没有别的变化；再之后的变化照常记`() = runBlocking {
        val pipeline = pipeline()
        seed(pipeline)
        local(pipeline).clear()

        val first = refresh(pipeline)
        assertEquals(0, first.changes)
        assertEquals(emptyList<ChangeEvent>(), changes())
        assertEquals(emptyList<ChangeEvent>(), first.events)
        assertTrue("提示重新算出来了，但不算新出现的", db.feedDao().findings().isNotEmpty())
        assertEquals(0, first.newFindings.size)
        assertEquals(listOf(a, b), db.stateDao().apps().map { it.packageName })
        assertEquals("信任标记清掉了，不会自己回来", 0, db.feedDao().trusts().size)
        assertEquals(1, db.feedDao().snapshotCount())

        // 之后真的新装了一个: 照常记成新安装。
        packages.result = Reading.Ok(listOf(app(a, mapOf(camera to true)), app(b), app("com.example.c")))
        val second = refresh(pipeline)
        assertEquals(listOf("com.example.c"), second.events.filterIsInstance<ChangeEvent.Installed>().map { it.packageName })
        assertEquals(1, second.changes)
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
    fun `清除时正好有刷新在跑 - 等它写完再清，不会清到一半又被写进去`() = runBlocking {
        val blocking = BlockingPackages(Reading.Ok(listOf(app(a), app(b))))
        val pipeline = pipeline(blocking)
        val running = async(Dispatchers.IO) { pipeline.refresh(RefreshTrigger.SCHEDULED) }
        check(blocking.entered.await(10, TimeUnit.SECONDS))
        val clearing = async(Dispatchers.IO) { local(pipeline).clear() }
        assertNull("刷新还没写完: 清除在等", withTimeoutOrNull(200) { clearing.await() })
        blocking.release.countDown()
        assertTrue(running.await() is RefreshOutcome.Done)
        clearing.await()
        assertEquals("刷新写进去的也清掉了", 0, rowsInAllTables())
    }

    @Test
    fun `清除期间来的刷新这一次不跑`() = runBlocking {
        val pipeline = pipeline()
        packages.result = Reading.Ok(listOf(app(a)))
        var during: RefreshOutcome? = null
        val blocked = LocalData(
            db, pipeline, DataExporter(db, "1.0"), notices, settings = { UserSettings() },
            alsoClear = { during = runBlocking { pipeline.refresh(RefreshTrigger.SCHEDULED) } }, dispatcher = Dispatchers.IO,
        )
        blocked.clear()
        assertEquals(RefreshOutcome.AlreadyRunning, during)
        assertEquals(0, rowsInAllTables())
        // 清完以后刷新照常。
        assertTrue(pipeline.refresh(RefreshTrigger.MANUAL) is RefreshOutcome.Done)
    }

    // ---------------------------------------------------------------- 导出

    @Test
    fun `导出 - 写进打开的那个流里，写完关掉；内容带着设置和每张表`() = runBlocking {
        val pipeline = pipeline()
        seed(pipeline)
        var closed = 0
        val out = object : ByteArrayOutputStream() {
            override fun close() {
                closed++
            }
        }
        val summary = local(pipeline).export { out }
        assertEquals(1, closed)
        val json = Json.parse(out.toString(Charsets.UTF_8.name())) as JsonValue.Obj
        assertEquals(JsonValue.Bool(true), (json.fields.getValue("settings") as JsonValue.Obj).fields.getValue("onboardingDone"))
        assertEquals(rowsInAllTables(), summary.rows)
        assertEquals(2, ((json.fields.getValue("tables") as JsonValue.Obj).fields.getValue("app") as JsonValue.Arr).items.size)
        // 导出不改数据库，之后刷新照常。
        assertTrue(pipeline.refresh(RefreshTrigger.MANUAL) is RefreshOutcome.Done)
    }

    @Test
    fun `导出 - 打不开、写到一半失败、关的时候失败，都抛出来；流都关了；之后还能再导出`() = runBlocking {
        val pipeline = pipeline()
        seed(pipeline)
        val local = local(pipeline)

        assertThrows(IOException::class.java) { runBlocking { local.export { null } } }
        assertThrows(IOException::class.java) { runBlocking { local.export { throw IOException("no access") } } }

        var closed = 0
        val failing = object : OutputStream() {
            override fun write(b: Int) = throw IOException("disk full")
            override fun write(b: ByteArray, off: Int, len: Int) = throw IOException("disk full")
            override fun close() {
                closed++
            }
        }
        assertEquals("disk full", assertThrows(IOException::class.java) { runBlocking { local.export { failing } } }.message)
        assertEquals(1, closed)

        val failsOnClose = object : ByteArrayOutputStream() {
            override fun close() = throw IOException("upload failed")
        }
        assertEquals("upload failed", assertThrows(IOException::class.java) { runBlocking { local.export { failsOnClose } } }.message)

        // 失败以后没有卡住: 刷新和导出都照常。
        assertTrue(pipeline.refresh(RefreshTrigger.MANUAL) is RefreshOutcome.Done)
        assertTrue(local.export { ByteArrayOutputStream() }.rows > 0)
    }

    @Test
    fun `导出期间来的刷新这一次不跑 - 导出的内容不会写到一半变了`() = runBlocking {
        val pipeline = pipeline()
        seed(pipeline)
        var during: RefreshOutcome? = null
        val out = object : ByteArrayOutputStream() {
            override fun close() {
                during = runBlocking { pipeline.refresh(RefreshTrigger.SCHEDULED) }
            }
        }
        val _ = local(pipeline).export { out }
        assertEquals(RefreshOutcome.AlreadyRunning, during)
    }
}
