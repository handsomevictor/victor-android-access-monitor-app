package io.github.handsomevictor.accessmonitor.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 数据库读写的测试。用只存在内存里的数据库，在电脑上的 JVM 里跑。 */
@RunWith(AndroidJUnit4::class)
class DaoTest {

    private lateinit var db: MonitorDatabase

    @Before
    fun open() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, MonitorDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun close() {
        db.close()
    }

    private fun app(name: String, version: Long = 1, removedAt: Long? = null) = AppEntity(
        packageName = name,
        uid = 10_001,
        label = "Label",
        versionCode = version,
        versionName = null,
        isSystem = false,
        hasLauncher = true,
        installer = null,
        signingSha256 = "aa,bb",
        targetSdk = 37,
        firstInstall = 1_000,
        lastUpdate = 2_000,
        sharedUserId = null,
        persistent = false,
        firstSeen = 3_000,
        removedAt = removedAt,
    )

    @Test
    fun `app - 存进去再读出来完全一样，NULL 还是 NULL`() {
        val dao = db.stateDao()
        val full = app("com.example.two").copy(versionName = "2.0", installer = "com.example.store", sharedUserId = "example.uid")
        dao.upsertApps(listOf(full, app("com.example.one")))
        assertEquals(listOf(app("com.example.one"), full), dao.apps())
        assertEquals(full, dao.app("com.example.two"))
        assertNull(dao.app("com.example.none"))
    }

    @Test
    fun `app - 同一个包名再存一次是更新，不是多一行`() {
        val dao = db.stateDao()
        dao.upsertApps(listOf(app("com.example.one", version = 1)))
        dao.upsertApps(listOf(app("com.example.one", version = 2)))
        assertEquals(listOf(app("com.example.one", version = 2)), dao.apps())
    }

    @Test
    fun `app - 标记卸载只改还装着的，保留最早发现的时间`() {
        val dao = db.stateDao()
        dao.upsertApps(listOf(app("com.example.one"), app("com.example.two")))
        assertEquals(1, dao.markRemoved("com.example.one", 5_000))
        assertEquals(0, dao.markRemoved("com.example.one", 9_000))
        assertEquals(0, dao.markRemoved("com.example.none", 9_000))
        assertEquals(listOf(app("com.example.one", removedAt = 5_000), app("com.example.two")), dao.apps())
    }

    @Test
    fun `权限 - 更新、按 App 查、删掉一项`() {
        val dao = db.stateDao()
        fun row(pkg: String, permission: String, granted: Boolean) = PermissionStateEntity(pkg, permission, granted, "DANGEROUS")
        dao.upsertPermissions(listOf(row("com.example.one", "p.CAMERA", false), row("com.example.one", "p.SMS", true), row("com.example.two", "p.CAMERA", true)))
        dao.upsertPermissions(listOf(row("com.example.one", "p.CAMERA", true)))
        assertEquals(listOf(row("com.example.one", "p.CAMERA", true), row("com.example.one", "p.SMS", true)), dao.permissionsOf("com.example.one"))
        assertEquals(1, dao.deletePermission("com.example.one", "p.SMS"))
        assertEquals(0, dao.deletePermission("com.example.one", "p.SMS"))
        assertEquals(listOf(row("com.example.one", "p.CAMERA", true), row("com.example.two", "p.CAMERA", true)), dao.permissions())
    }

    @Test
    fun `特殊权限 - 重复插入不报错也不多一行`() {
        val dao = db.stateDao()
        val sms = SpecialAccessEntity("com.example.one", "DEFAULT_SMS")
        val overlay = SpecialAccessEntity("com.example.one", "OVERLAY")
        dao.insertSpecialAccess(listOf(sms, overlay))
        dao.insertSpecialAccess(listOf(sms))
        assertEquals(listOf(sms, overlay), dao.specialAccess())
        assertEquals(1, dao.deleteSpecialAccess("com.example.one", "OVERLAY"))
        assertEquals(listOf(sms), dao.specialAccess())
    }

    @Test
    fun `未授予的观察时间 - 已有的记录不被覆盖，保留最早的时间`() {
        val dao = db.stateDao()
        dao.insertPermissionSeen(listOf(PermissionSeenEntity("com.example.one", "p.CAMERA", 1_000)))
        dao.insertPermissionSeen(listOf(PermissionSeenEntity("com.example.one", "p.CAMERA", 9_000), PermissionSeenEntity("com.example.one", "p.SMS", 9_000)))
        assertEquals(
            listOf(PermissionSeenEntity("com.example.one", "p.CAMERA", 1_000), PermissionSeenEntity("com.example.one", "p.SMS", 9_000)),
            dao.permissionSeen(),
        )
        assertEquals(1, dao.deletePermissionSeen("com.example.one", "p.CAMERA"))
        assertEquals(listOf(PermissionSeenEntity("com.example.one", "p.SMS", 9_000)), dao.permissionSeen())
    }

    @Test
    fun `读取情况 - 更新后界面订阅能拿到新的值`() = runBlocking {
        val dao = db.stateDao()
        val failed = ReadStateEntity("appops", lastAttempt = 5_000, lastOk = null, okSince = null, reason = "NOT_GRANTED", detail = null)
        dao.upsertReadStates(listOf(failed))
        assertEquals(listOf(failed), dao.observeReadStates().first())
        val ok = failed.copy(lastAttempt = 6_000, lastOk = 6_000, okSince = 6_000, reason = null)
        dao.upsertReadStates(listOf(ok, ReadStateEntity("packages", 6_000, 6_000, 1_000, null, null)))
        assertEquals(listOf(ok, ReadStateEntity("packages", 6_000, 6_000, 1_000, null, null)), dao.readStates())
        assertEquals(dao.readStates(), dao.observeReadStates().first())
    }

    @Test
    fun `最近访问 - 更新当前值`() = runBlocking {
        val dao = db.opsDao()
        val first = OpLastEntity("com.example.one", "android:camera", "ALLOWED", lastAccessFg = 1_000, lastAccessBg = null, lastReject = null, lastDurationMs = null, running = false)
        dao.upsertOpLast(listOf(first))
        val second = first.copy(lastAccessBg = 2_000, lastDurationMs = 30, running = true)
        dao.upsertOpLast(listOf(second, first.copy(packageName = "com.example.two")))
        assertEquals(listOf(second, first.copy(packageName = "com.example.two")), dao.opLast())
        assertEquals(listOf(second), dao.observeOpLastOf("com.example.one").first())
    }

    @Test
    fun `时间线 - 同一个点只存一次，按时间查，清掉旧的`() = runBlocking {
        val dao = db.opsDao()
        fun event(time: Long, background: Boolean = true, pkg: String = "com.example.one", op: String = "android:camera") =
            OpEventEntity(packageName = pkg, op = op, time = time, durationMs = null, background = background, source = "SNAPSHOT")
        val ids = dao.insertEvents(listOf(event(1_000), event(2_000), event(2_000, background = false), event(3_000, pkg = "com.example.two", op = "android:record_audio")))
        assertEquals(4, ids.count { it > 0 })
        // 编号具体是多少由数据库决定，这里只关心: 没存进去的是 -1，存进去的是正数。
        assertEquals(listOf(false, true), dao.insertEvents(listOf(event(2_000), event(4_000, background = false))).map { it > 0 })

        assertEquals(listOf(2_000L, 2_000L, 3_000L, 4_000L), dao.eventsSince(2_000).map { it.time })
        assertEquals(listOf(4_000L, 2_000L, 2_000L), dao.observeEventsOf("com.example.one", 2_000).first().map { it.time })
        assertEquals(listOf("android:camera"), dao.backgroundOpsOf("com.example.one"))
        assertEquals(listOf("android:record_audio"), dao.backgroundOpsOf("com.example.two"))
        assertEquals(emptyList<String>(), dao.backgroundOpsOf("com.example.none"))

        assertEquals(1, dao.deleteEventsBefore(2_000))
        assertEquals(listOf(2_000L, 2_000L, 3_000L, 4_000L), dao.eventsSince(0).map { it.time })
    }

    @Test
    fun `流量存档 - 同一天同一个 UID 同一种网络只有一行，清理时刚好在起点上的保留`() = runBlocking {
        val dao = db.usageDao()
        fun row(day: Long, tx: Long, uid: Int = 10_001, network: String = "WIFI") = NetDailyEntity(uid, day, network, rxFg = 1, txFg = 2, rxBg = 3, txBg = tx)
        dao.upsertNet(listOf(row(1_000, 10), row(2_000, 20), row(2_000, 21, network = "MOBILE"), row(2_000, 22, uid = 10_002)))
        dao.upsertNet(listOf(row(2_000, 99)))
        assertEquals(listOf(row(2_000, 99), row(2_000, 21, network = "MOBILE"), row(2_000, 22, uid = 10_002)).sortedWith(compareBy({ it.uid }, { it.network })), dao.netSince(2_000))
        assertEquals(listOf(row(2_000, 21, network = "MOBILE"), row(2_000, 99)), dao.observeNetOf(10_001, 1_500).first())
        assertEquals(1, dao.deleteNetBefore(2_000))
        assertEquals(3, dao.netSince(0).size)
    }

    @Test
    fun `流量存档 - 每个 UID 的后台和全部流量的合计，只算起点那天以后的；最早的一天`() = runBlocking {
        val dao = db.usageDao()
        assertEquals(emptyList<UidTrafficRow>(), dao.observeTraffic(0).first())
        assertNull(dao.observeEarliestNetDay().first())
        fun row(uid: Int, day: Long, network: String, fg: Long, bg: Long) = NetDailyEntity(uid, day, network, rxFg = fg, txFg = 2 * fg, rxBg = bg, txBg = 3 * bg)
        dao.upsertNet(
            listOf(
                row(10_001, 1_000, "WIFI", fg = 100, bg = 1),
                row(10_001, 2_000, "WIFI", fg = 10, bg = 2),
                row(10_001, 2_000, "MOBILE", fg = 0, bg = 5),
                row(10_001, 3_000, "WIFI", fg = 1, bg = 0),
                row(10_002, 2_000, "WIFI", fg = 7, bg = 0),
            ),
        )
        assertEquals(
            listOf(UidTrafficRow(10_001, background = 28, total = 61), UidTrafficRow(10_002, background = 0, total = 21)),
            dao.observeTraffic(2_000).first(),
        )
        assertEquals(listOf(UidTrafficRow(10_001, background = 0, total = 3)), dao.observeTraffic(2_001).first())
        assertEquals(emptyList<UidTrafficRow>(), dao.observeTraffic(3_001).first())
        assertEquals(1_000L, dao.observeEarliestNetDay().first())
    }

    @Test
    fun `使用情况存档 - 按一天的结束时间查和清理`() {
        val dao = db.usageDao()
        fun day(start: Long, fg: Long = 5, pkg: String = "com.example.one") = UsageDailyEntity(pkg, start, start + 100, fg, 0, null)
        dao.upsertUsage(listOf(day(0), day(100), day(200), day(100, pkg = "com.example.two")))
        dao.upsertUsage(listOf(day(100, fg = 77).copy(lastUsed = 150)))
        assertEquals(listOf(day(100, fg = 77).copy(lastUsed = 150), day(100, pkg = "com.example.two"), day(200)), dao.usageSince(100))
        assertEquals(1, dao.deleteUsageBefore(100))
        assertEquals(3, dao.usageSince(0).size)
    }

    @Test
    fun `快照和变化记录 - 编号自动生成，最新的排在前面，清掉旧的`() = runBlocking {
        val dao = db.feedDao()
        assertNull(dao.latestSnapshot())
        assertNull(dao.observeLatestSnapshot().first())
        val first = dao.insertSnapshot(SnapshotEntity(time = 1_000, trigger = "open"))
        val second = dao.insertSnapshot(SnapshotEntity(time = 2_000, trigger = "scheduled"))
        assertEquals(listOf(1L, 2L), listOf(first, second))
        assertEquals(SnapshotEntity(2, 2_000, "scheduled"), dao.latestSnapshot())
        assertEquals(2, dao.snapshotCount())

        fun change(snapshot: Long, time: Long, pkg: String) = ChangeEventEntity(snapshotId = snapshot, time = time, packageName = pkg, type = "Installed", detailJson = "{}")
        dao.insertChanges(listOf(change(first, 1_000, "com.example.one"), change(first, 1_000, "com.example.two")))
        dao.insertChanges(listOf(change(second, 2_000, "com.example.one")))
        assertEquals(listOf(1L, 2L, 3L), dao.changesSince(0).map { it.id })
        assertEquals(listOf(3L), dao.changesSince(1_001).map { it.id })
        assertEquals(listOf(3L, 2L), dao.observeChanges(limit = 2).first().map { it.id })
        assertEquals(listOf(3L, 1L), dao.observeChangesOf("com.example.one", limit = 10).first().map { it.id })

        assertEquals(2, dao.deleteChangesBefore(2_000))
        assertEquals(1, dao.deleteSnapshotsBefore(2_000))
        assertEquals(listOf(3L), dao.changesSince(0).map { it.id })
        assertEquals(1, dao.snapshotCount())
    }

    @Test
    fun `提示和信任标记 - 更新、删除、重复标记不报错`() = runBlocking {
        val dao = db.feedDao()
        val finding = FindingEntity("com.example.one", "R19", "HIGH", "[]", firstSeen = 1_000, lastSeen = 1_000)
        dao.upsertFindings(listOf(finding, finding.copy(ruleId = "R02", severity = "MEDIUM")))
        dao.upsertFindings(listOf(finding.copy(lastSeen = 2_000)))
        assertEquals(listOf(finding.copy(ruleId = "R02", severity = "MEDIUM"), finding.copy(lastSeen = 2_000)), dao.findings())
        assertEquals(dao.findings(), dao.observeFindings().first())
        assertEquals(1, dao.deleteFinding("com.example.one", "R02"))
        assertEquals(0, dao.deleteFinding("com.example.one", "R02"))
        assertEquals(listOf(finding.copy(lastSeen = 2_000)), dao.findings())

        dao.insertTrust(TrustEntity("com.example.one", "R19", 1_000))
        dao.insertTrust(TrustEntity("com.example.one", "R19", 9_000))
        assertEquals(listOf(TrustEntity("com.example.one", "R19", 1_000)), dao.trusts())
        assertEquals(dao.trusts(), dao.observeTrusts().first())
        assertEquals(1, dao.deleteTrust("com.example.one", "R19"))
        assertEquals(emptyList<TrustEntity>(), dao.trusts())
    }
}
