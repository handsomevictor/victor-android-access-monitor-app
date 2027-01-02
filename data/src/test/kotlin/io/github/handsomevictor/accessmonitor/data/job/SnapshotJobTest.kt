package io.github.handsomevictor.accessmonitor.data.job

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.DAY
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.HOUR
import io.github.handsomevictor.accessmonitor.data.db.AppEntity
import io.github.handsomevictor.accessmonitor.data.db.CaptureFlowEntity
import io.github.handsomevictor.accessmonitor.data.db.CaptureSessionEntity
import io.github.handsomevictor.accessmonitor.data.db.ChangeEventEntity
import io.github.handsomevictor.accessmonitor.data.db.FindingEntity
import io.github.handsomevictor.accessmonitor.data.db.MonitorDatabase
import io.github.handsomevictor.accessmonitor.data.db.NetDailyEntity
import io.github.handsomevictor.accessmonitor.data.db.OpEventEntity
import io.github.handsomevictor.accessmonitor.data.db.SnapshotEntity
import io.github.handsomevictor.accessmonitor.data.db.TrustEntity
import io.github.handsomevictor.accessmonitor.data.db.UsageDailyEntity
import io.github.handsomevictor.accessmonitor.data.gateway.FakeAppOpsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeNetStatsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakePackageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeSpecialAccessGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeUsageGateway
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshOutcome
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshPipeline
import io.github.handsomevictor.accessmonitor.data.refresh.RetentionCleaner
import io.github.handsomevictor.accessmonitor.data.refresh.Sources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 定时快照任务和保留期清理。 */
@RunWith(AndroidJUnit4::class)
class SnapshotJobTest {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var db: MonitorDatabase
    private var now = 1_000 * DAY + 10 * HOUR
    private var period = RetentionPeriod.DAYS_90

    @Before
    fun open() {
        db = Room.inMemoryDatabaseBuilder(context, MonitorDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun close() {
        db.close()
    }

    private fun cleaner() = RetentionCleaner(db, clock = { now })

    // ---------------------------------------------------------------- 登记

    @Test
    fun `登记的任务 - 每 6 小时一次，设备空闲并且电量不低，不要求充电，重启后仍有效`() {
        assertTrue(SnapshotSchedule.ensureScheduled(context))
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val job = scheduler.allPendingJobs.single()
        assertEquals(SnapshotSchedule.JOB_ID, job.id)
        assertEquals(ComponentName(context, SnapshotJobService::class.java), job.service)
        assertEquals(true, job.isPeriodic)
        assertEquals("硬性要求: 周期不小于 6 小时", 6 * HOUR, job.intervalMillis)
        assertEquals(true, job.isRequireDeviceIdle)
        assertEquals(true, job.isRequireBatteryNotLow)
        assertEquals(false, job.isRequireCharging)
        assertEquals(true, job.isPersisted)
        assertEquals("不要求联网", JobInfo.NETWORK_TYPE_NONE, @Suppress("DEPRECATION") job.networkType)
    }

    @Test
    fun `已经登记并且条件一样时不重新登记；条件不一样时换成新的`() {
        assertTrue(SnapshotSchedule.ensureScheduled(context))
        assertEquals("重新登记会让周期从头算", false, SnapshotSchedule.ensureScheduled(context))

        val scheduler = context.getSystemService(JobScheduler::class.java)
        val old = JobInfo.Builder(SnapshotSchedule.JOB_ID, ComponentName(context, SnapshotJobService::class.java))
            .setPeriodic(24 * HOUR)
            .setRequiresCharging(true)
            .build()
        assertEquals(JobScheduler.RESULT_SUCCESS, scheduler.schedule(old))
        assertTrue(SnapshotSchedule.ensureScheduled(context))
        assertEquals(listOf(6 * HOUR to false), scheduler.allPendingJobs.map { it.intervalMillis to it.isRequireCharging })
    }

    @Test
    fun `用户关掉定时快照 - 任务取消；再打开 - 重新登记；重复调用不改动`() {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        assertEquals("本来就没有登记", false, SnapshotSchedule.apply(context, enabled = false))
        assertTrue(SnapshotSchedule.apply(context, enabled = true))
        assertEquals(1, scheduler.allPendingJobs.size)
        assertEquals("已经登记了", false, SnapshotSchedule.apply(context, enabled = true))

        assertTrue(SnapshotSchedule.apply(context, enabled = false))
        assertEquals(0, scheduler.allPendingJobs.size)
        assertNull(SnapshotSchedule.status(context))
        assertEquals("已经取消了", false, SnapshotSchedule.apply(context, enabled = false))

        assertTrue(SnapshotSchedule.apply(context, enabled = true))
        assertEquals(listOf(6 * HOUR), scheduler.allPendingJobs.map { it.intervalMillis })
    }

    @Test
    fun `取消只动本 App 的这一个任务`() {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val other = JobInfo.Builder(SnapshotSchedule.JOB_ID + 1, ComponentName(context, SnapshotJobService::class.java)).setPeriodic(24 * HOUR).build()
        assertEquals(JobScheduler.RESULT_SUCCESS, scheduler.schedule(other))
        assertTrue(SnapshotSchedule.ensureScheduled(context))
        assertTrue(SnapshotSchedule.cancel(context))
        assertEquals(listOf(SnapshotSchedule.JOB_ID + 1), scheduler.allPendingJobs.map { it.id })
    }

    // ---------------------------------------------------------------- 保留期清理

    private fun seed(time: Long, tag: String) {
        check(db.opsDao().insertEvents(listOf(OpEventEntity(packageName = "com.example.$tag", op = "android:camera", time = time, durationMs = null, background = true, source = "SNAPSHOT"))).size == 1)
        // 使用情况一行是一段时间: 整段都在保留期起点之前（结束时间不晚于起点）才删。
        db.usageDao().upsertUsage(listOf(UsageDailyEntity("com.example.$tag", time - HOUR, time + 1, 1, 0, null)))
        val snapshot = db.feedDao().insertSnapshot(SnapshotEntity(time = time, trigger = "scheduled"))
        db.feedDao().insertChanges(listOf(ChangeEventEntity(snapshotId = snapshot, time = time, packageName = "com.example.$tag", type = "x", detailJson = "{}")))
        db.stateDao().upsertApps(listOf(removedApp("com.example.$tag", removedAt = time)))
    }

    private fun removedApp(name: String, removedAt: Long?) =
        AppEntity(name, 10_001, name, 1, "1", false, true, null, "", 35, 1, 1, null, false, firstSeen = 1, removedAt = removedAt)

    @Test
    fun `清理 - 早于保留期的历史删掉，保留期内的一条不少，当前状态和提示不动`() {
        val cutoff = now - 90 * DAY
        seed(cutoff - 1, "old")
        seed(cutoff, "edge")
        seed(now - DAY, "recent")
        // 流量一行是一整天: 整天都在保留期之外才删。
        val oldDay = Math.floorDiv(cutoff, DAY) * DAY - DAY
        db.usageDao().upsertNet(listOf(NetDailyEntity(1, oldDay, "WIFI", 1, 1, 1, 1), NetDailyEntity(1, oldDay + DAY, "WIFI", 1, 1, 1, 1), NetDailyEntity(1, now - DAY, "WIFI", 1, 1, 1, 1)))
        db.stateDao().upsertApps(listOf(removedApp("com.example.installed", removedAt = null)))
        db.feedDao().upsertFindings(listOf(FindingEntity("com.example.installed", "R17", "LOW", "[]", 1, 1)))
        db.feedDao().insertTrust(TrustEntity("com.example.installed", "R17", 1))

        assertEquals("旧的: 时间线 1、使用 1、变化 1、快照 1、卸载的 App 1、流量 1", 6, cleaner().cleanIfDue(period))
        val kept = listOf("com.example.edge", "com.example.recent")
        assertEquals(kept, db.opsDao().eventsSince(0).map { it.packageName })
        assertEquals(kept, db.usageDao().usageSince(0).map { it.packageName })
        assertEquals(kept, db.feedDao().changesSince(0).map { it.packageName })
        assertEquals(2, db.feedDao().snapshotCount())
        assertEquals(listOf("com.example.edge", "com.example.installed", "com.example.recent"), db.stateDao().apps().map { it.packageName })
        assertEquals("跨着保留期起点的那一天留着", listOf(oldDay + DAY, now - DAY), db.usageDao().netSince(0).map { it.day })
        assertEquals(1, db.feedDao().findings().size)
        assertEquals(1, db.feedDao().trusts().size)
    }

    private fun captureSession(startedAt: Long, endedAt: Long?): Long =
        db.captureDao().insertSession(CaptureSessionEntity(startedAt = startedAt, endedAt = endedAt, scope = "*"))

    /** 一行连接记录。同一次会话里用端口区分各行。 */
    private fun captureFlow(sessionId: Long, port: Int, firstSeen: Long, lastSeen: Long = firstSeen) = CaptureFlowEntity(
        sessionId = sessionId, uid = 10_001, packageName = "com.example.a", proto = "TCP", dstIp = "192.0.2.1", dstPort = port,
        host = "", hostSource = "NONE", bytesUp = 1, bytesDown = 1, firstSeen = firstSeen, lastSeen = lastSeen, count = 1,
    )

    private fun portsOf(sessionId: Long): List<Int> = runBlocking { db.captureDao().observeFlowsOf(sessionId).first().map { it.dstPort }.sorted() }

    @Test
    fun `清理 - 已经结束的抓包按整次删，只看结束时间`() {
        val cutoff = now - 90 * DAY
        val capture = db.captureDao()
        val old = captureSession(cutoff - HOUR, cutoff - 1)
        val edge = captureSession(cutoff - HOUR, cutoff)
        // 开始得早、结束在保留期内: 整次留着，连它早于保留期的那条记录也留着，不按记录删。
        val straddling = captureSession(cutoff - HOUR, cutoff + HOUR)
        capture.insertFlows(
            listOf(
                captureFlow(old, 1, cutoff - HOUR), captureFlow(old, 2, cutoff - 2),
                captureFlow(edge, 1, cutoff - 2),
                captureFlow(straddling, 1, cutoff - 2), captureFlow(straddling, 2, cutoff + 1),
            ),
        )

        assertEquals("一次会话加它的两条记录", 3, cleaner().cleanIfDue(period))
        assertNull(capture.session(old))
        assertEquals(listOf(edge, straddling), listOf(edge, straddling).filter { capture.session(it) != null })
        assertEquals("旧会话的记录不留", emptyList<Int>(), portsOf(old))
        assertEquals(listOf(1), portsOf(edge))
        assertEquals("结束在保留期内的: 早于保留期的那一行也留着", listOf(1, 2), portsOf(straddling))
    }

    @Test
    fun `清理 - 还没结束的抓包按记录删，看每一行最近一次出现的时间；会话那一行留着`() {
        val cutoff = now - 90 * DAY
        val capture = db.captureDao()
        val running = captureSession(cutoff - 10 * DAY, null)
        capture.insertFlows(
            listOf(
                // 超过保留期没有再出现: 删。
                captureFlow(running, 1, cutoff - 10 * DAY),
                captureFlow(running, 2, cutoff - DAY, lastSeen = cutoff - 1),
                // 正好在保留期的起点上: 留着，和别的历史记录一样。
                captureFlow(running, 3, cutoff - DAY, lastSeen = cutoff),
                // 很早就出现、最近还在出现: 留着，只看最近一次。
                captureFlow(running, 4, cutoff - 10 * DAY, lastSeen = now - HOUR),
                captureFlow(running, 5, now - HOUR),
            ),
        )

        assertEquals("两行过期的记录", 2, cleaner().cleanIfDue(period))
        assertEquals(listOf(3, 4, 5), portsOf(running))
        assertEquals("会话还在，仍然没有结束时间", CaptureSessionEntity(running, cutoff - 10 * DAY, null, "*"), capture.session(running))
    }

    @Test
    fun `清理 - 还没结束的抓包记录全部过期时，会话那一行也留着`() {
        val cutoff = now - 90 * DAY
        val capture = db.captureDao()
        val running = captureSession(cutoff - 10 * DAY, null)
        capture.insertFlows(listOf(captureFlow(running, 1, cutoff - 10 * DAY), captureFlow(running, 2, cutoff - 2)))

        assertEquals(2, cleaner().cleanIfDue(period))
        assertEquals(emptyList<Int>(), portsOf(running))
        assertEquals(listOf(running), capture.unfinishedSessions().map { it.id })
    }

    @Test
    fun `清理 - 还没结束的和已经结束的抓包在一起时各按各的办`() {
        val cutoff = now - 90 * DAY
        val capture = db.captureDao()
        val old = captureSession(cutoff - 20 * DAY, cutoff - 15 * DAY)
        val kept = captureSession(cutoff - 14 * DAY, cutoff + DAY)
        val running = captureSession(cutoff - 10 * DAY, null)
        capture.insertFlows(
            listOf(
                captureFlow(old, 1, cutoff - 16 * DAY),
                captureFlow(kept, 1, cutoff - 12 * DAY), captureFlow(kept, 2, cutoff + HOUR),
                captureFlow(running, 1, cutoff - 9 * DAY), captureFlow(running, 2, now - HOUR),
            ),
        )

        assertEquals("旧的一次连它的一行，加上进行中那一次过期的一行", 3, cleaner().cleanIfDue(period))
        assertNull(capture.session(old))
        assertEquals("已经结束、还在保留期内的: 一行不少", listOf(1, 2), portsOf(kept))
        assertEquals(listOf(2), portsOf(running))
    }

    @Test
    fun `清理 - 进行中的抓包也是一天最多清一次，保留多久按清理时选的算`() {
        val capture = db.captureDao()
        val running = captureSession(now - 400 * DAY, null)
        capture.insertFlows(listOf(captureFlow(running, 1, now - 400 * DAY), captureFlow(running, 2, now - 100 * DAY), captureFlow(running, 3, now - 40 * DAY)))

        period = RetentionPeriod.DAYS_365
        assertEquals(1, cleaner().cleanIfDue(period))
        assertEquals(listOf(2, 3), portsOf(running))

        period = RetentionPeriod.DAYS_30
        now += 23 * HOUR
        assertNull("不到一天", cleaner().cleanIfDue(period))
        assertEquals(listOf(2, 3), portsOf(running))
        now += HOUR
        assertEquals(2, cleaner().cleanIfDue(period))
        assertEquals(emptyList<Int>(), portsOf(running))
    }

    @Test
    fun `清理 - 一天最多一次；保留期改短后下一次清理按新的算`() {
        seed(now - 40 * DAY, "forty")
        assertEquals(0, cleaner().cleanIfDue(period))
        assertEquals(now, db.stateDao().readStates().single { it.source == Sources.RETENTION }.lastOk)

        period = RetentionPeriod.DAYS_30
        now += 23 * HOUR
        assertNull("不到一天", cleaner().cleanIfDue(period))
        assertEquals(1, db.feedDao().snapshotCount())
        now += HOUR
        assertEquals(5, cleaner().cleanIfDue(period))
        assertEquals(0, db.feedDao().snapshotCount())

        // 时钟被往回调了: 照常清，不会卡住。
        now -= 10 * DAY
        assertEquals(0, cleaner().cleanIfDue(period))
    }

    // ---------------------------------------------------------------- 一次定时快照

    @Test
    fun `一次定时快照 - 刷新一次（标成定时触发），到时间了顺便清理`() = runBlocking {
        val packages = FakePackageGateway(
            Reading.Ok(listOf(AppState(AppRecord("com.example.a", 10_001, "A", 1, "1", false, true, null, emptySet(), 35, 1, 1)))),
        )
        val pipeline = RefreshPipeline(db, packages, FakeSpecialAccessGateway(), FakeAppOpsGateway(), FakeNetStatsGateway(), FakeUsageGateway(), clock = { now }, dispatcher = Dispatchers.Unconfined)
        val runner = SnapshotRunner(pipeline, cleaner(), { period }, Dispatchers.Unconfined)

        val first = runner.run()
        assertTrue(first.outcome is RefreshOutcome.Done)
        assertEquals(0, first.cleanedRows)
        assertEquals("scheduled", db.feedDao().latestSnapshot()!!.trigger)
        assertEquals(1, packages.calls)

        now += 6 * HOUR
        // 保留期是每次运行时现读的: 这里改了，下一次到时间的清理就按新的算。
        period = RetentionPeriod.DAYS_30
        val second = runner.run()
        assertTrue(second.outcome is RefreshOutcome.Done)
        assertNull("离上次清理不到一天", second.cleanedRows)
        assertEquals(2, db.feedDao().snapshotCount())

        // 40 天前的记录: 按 90 天算要留着，按刚改的 30 天算要删。
        seed(now - 40 * DAY, "old")
        now += DAY
        val third = runner.run()
        assertEquals("时间线 1、使用 1、变化 1、快照 1、卸载的 App 1", 5, third.cleanedRows)
    }
}
