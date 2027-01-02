package io.github.handsomevictor.accessmonitor.data.repo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.net.CaptureAppSummary
import io.github.handsomevictor.accessmonitor.core.net.CaptureFlow
import io.github.handsomevictor.accessmonitor.core.net.CaptureScope
import io.github.handsomevictor.accessmonitor.core.net.CaptureSession
import io.github.handsomevictor.accessmonitor.core.net.FlowMerge
import io.github.handsomevictor.accessmonitor.core.net.FlowProtocol
import io.github.handsomevictor.accessmonitor.core.net.FlowSample
import io.github.handsomevictor.accessmonitor.core.net.HostSource
import io.github.handsomevictor.accessmonitor.core.net.IpAddress
import io.github.handsomevictor.accessmonitor.core.net.MergedFlow
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.DAY
import io.github.handsomevictor.accessmonitor.data.db.CaptureFlowEntity
import io.github.handsomevictor.accessmonitor.data.db.CaptureSessionEntity
import io.github.handsomevictor.accessmonitor.data.db.MonitorDatabase
import io.github.handsomevictor.accessmonitor.data.refresh.RetentionCleaner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 抓包记录的读写: 会话的开始、结束和收尾，连接记录的合并写入，几种读法，删除。用内存里的数据库测。 */
@RunWith(AndroidJUnit4::class)
class CaptureRepositoryTest {

    private lateinit var db: MonitorDatabase
    private lateinit var repository: CaptureRepository
    private var now = 1_000_000L
    private val a = "com.example.a"
    private val b = "com.example.b"

    @Before
    fun open() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MonitorDatabase::class.java).allowMainThreadQueries().build()
        repository = CaptureRepository(db, clock = { now }, dispatcher = Dispatchers.Unconfined)
    }

    @After
    fun close() {
        db.close()
    }

    private fun ip(text: String): IpAddress = IpAddress.parse(text)!!

    private fun sample(
        host: String? = "example.com",
        source: HostSource = if (host == null) HostSource.NONE else HostSource.SNI,
        uid: Int = 10_001,
        packageName: String? = a,
        protocol: FlowProtocol = FlowProtocol.TCP,
        address: String = "192.0.2.10",
        port: Int = 443,
        up: Long = 100,
        down: Long = 1_000,
        first: Long = now,
        last: Long = first,
        connections: Int = 1,
    ) = FlowSample(uid, packageName, protocol, ip(address), port, host, source, up, down, first, last, connections)

    private fun countOf(table: String): Int = db.query("SELECT COUNT(*) FROM `$table`", null).use {
        check(it.moveToFirst())
        it.getInt(0)
    }

    private suspend fun stored(session: Long): List<MergedFlow> = repository.flows(session).first().map { it.flow }

    // ---------------------------------------------------------------- 会话

    @Test
    fun `还没抓过 - 全部是空的，不是报错`() = runBlocking {
        assertEquals(emptyList<CaptureSession>(), repository.sessions.first())
        assertNull(repository.session(1).first())
        assertEquals(emptyList<CaptureFlow>(), repository.flows(1).first())
        assertEquals(emptyList<CaptureFlow>(), repository.flowsOf(a).first())
        assertEquals(emptyList<CaptureFlow>(), repository.allFlows.first())
        assertEquals(emptyList<CaptureAppSummary>(), repository.summary(1).first())
        assertEquals(0, repository.closeUnfinished())
        assertFalse(repository.end(1))
        assertFalse(repository.delete(1))
    }

    @Test
    fun `开始和结束 - 开始时没有结束时间，结束时写上；范围原样读回来；新的会话在前`() = runBlocking {
        val first = repository.start(CaptureScope.All)
        assertEquals(CaptureSession(first, startedAt = 1_000_000, endedAt = null, scope = CaptureScope.All), repository.session(first).first())
        assertFalse(repository.session(first).first()!!.finished)

        now += 60_000
        assertTrue(repository.end(first))
        assertEquals(1_060_000L, repository.session(first).first()!!.endedAt)

        now += 1_000
        val scope = CaptureScope.Selected(setOf(b, a))
        val second = repository.start(scope)
        assertTrue(second > first)
        assertEquals(
            listOf(
                CaptureSession(second, startedAt = 1_061_000, endedAt = null, scope = scope),
                CaptureSession(first, startedAt = 1_000_000, endedAt = 1_060_000, scope = CaptureScope.All),
            ),
            repository.sessions.first(),
        )
        assertEquals("$a,$b", db.captureDao().session(second)!!.scope)
        assertEquals("*", db.captureDao().session(first)!!.scope)
    }

    @Test
    fun `结束 - 只写一次，再结束不改原来的时间；没有这个会话是 false；时钟被往回调过时不早于开始时间`() = runBlocking {
        val session = repository.start(CaptureScope.All)
        now += 5_000
        assertTrue(repository.end(session))
        now += 5_000
        assertFalse(repository.end(session))
        assertEquals(1_005_000L, repository.session(session).first()!!.endedAt)
        assertFalse(repository.end(session + 100))

        val later = repository.start(CaptureScope.All)
        now -= 500_000
        assertTrue(repository.end(later))
        val ended = repository.session(later).first()!!
        assertEquals(ended.startedAt, ended.endedAt)
    }

    @Test
    fun `没结束的会话收尾 - 结束时间补成最后一条记录的时间；一条记录都没有的补成开始时间；已经结束的不动`() = runBlocking {
        val finished = repository.start(CaptureScope.All)
        now += 1_000
        check(repository.end(finished))

        // 直接往库里放两个没结束的: 正常只会有一个，这里看的是有几个收几个。
        val dao = db.captureDao()
        val withFlows = dao.insertSession(CaptureSessionEntity(startedAt = 2_000_000, endedAt = null, scope = "*"))
        val empty = dao.insertSession(CaptureSessionEntity(startedAt = 3_000_000, endedAt = null, scope = "*"))
        assertTrue(repository.record(withFlows, listOf(sample(first = 2_000_100, last = 2_004_000), sample(host = "www.example.org", first = 2_000_200, last = 2_009_000))))

        // 过了很久才收尾: 补的是最后一条记录的时间，不是现在。
        now = 9_000_000
        assertEquals(2, repository.closeUnfinished())
        assertEquals(2_009_000L, repository.session(withFlows).first()!!.endedAt)
        assertEquals(3_000_000L, repository.session(empty).first()!!.endedAt)
        assertEquals(1_001_000L, repository.session(finished).first()!!.endedAt)
        assertEquals(emptyList<CaptureSessionEntity>(), dao.unfinishedSessions())

        // 都收过了，再来一次什么都不做。
        assertEquals(0, repository.closeUnfinished())
        assertEquals(2_009_000L, repository.session(withFlows).first()!!.endedAt)
    }

    @Test
    fun `没结束的会话收尾 - 记录的时间比开始还早时，结束时间不早于开始时间`() = runBlocking {
        val session = repository.start(CaptureScope.All)
        assertTrue(repository.record(session, listOf(sample(first = 10, last = 20))))
        assertEquals(1, repository.closeUnfinished())
        assertEquals(1_000_000L, repository.session(session).first()!!.endedAt)
    }

    @Test
    fun `开始新的会话 - 以前没结束的先收尾，同一时间最多一个没结束的`() = runBlocking {
        val first = repository.start(CaptureScope.All)
        assertTrue(repository.record(first, listOf(sample(first = 1_000_500, last = 1_002_000))))
        now += 600_000
        val second = repository.start(CaptureScope.All)
        assertEquals(1_002_000L, repository.session(first).first()!!.endedAt)
        assertEquals(listOf(second), repository.sessions.first().filterNot { it.finished }.map { it.id })
        // 收过尾的会话不再接受记录。
        assertFalse(repository.record(first, listOf(sample())))
        assertEquals(1, stored(first).size)
    }

    // ---------------------------------------------------------------- 写入连接记录

    @Test
    fun `写入 - 和库里已有的同一行合并，不插重复的行；不同的行各是各的`() = runBlocking {
        val session = repository.start(CaptureScope.All)
        assertTrue(repository.record(session, listOf(sample(source = HostSource.DNS, up = 10, down = 20, first = 1_000_300, last = 1_000_400))))
        assertTrue(
            repository.record(
                session,
                listOf(
                    // 同一条连接补报新增的字节数: 次数不加。
                    sample(source = HostSource.DNS, up = 5, down = 500, first = 1_000_300, last = 1_003_000, connections = 0),
                    // 又一条新连接，这次是从握手里看到的域名: 来源换成更直接的。
                    sample(source = HostSource.SNI, up = 1, down = 2, first = 1_000_100, last = 1_000_200),
                    sample(host = null, up = 7, down = 8, first = 1_000_500, last = 1_000_600),
                ),
            ),
        )
        assertEquals(2, countOf("capture_flow"))
        assertEquals(
            listOf(
                MergedFlow(10_001, a, FlowProtocol.TCP, ip("192.0.2.10"), 443, "example.com", HostSource.SNI, 16, 522, 1_000_100, 1_003_000, 2),
                MergedFlow(10_001, a, FlowProtocol.TCP, ip("192.0.2.10"), 443, null, HostSource.NONE, 7, 8, 1_000_500, 1_000_600, 1),
            ),
            stored(session),
        )
        // 同一行的编号不变: 是改了那一行，不是删了重插。
        val ids = repository.flows(session).first().map { it.id }
        assertTrue(repository.record(session, listOf(sample(up = 1, down = 1))))
        assertEquals(ids, repository.flows(session).first().map { it.id })
    }

    @Test
    fun `写入 - App、协议、地址、端口、域名有一样不同就是不同的行；同样的再来一遍行数不变`() = runBlocking {
        val session = repository.start(CaptureScope.All)
        val different = listOf(
            sample(),
            sample(uid = 10_002),
            sample(packageName = b),
            sample(packageName = null),
            sample(protocol = FlowProtocol.UDP),
            sample(address = "192.0.2.11"),
            sample(address = "2001:db8::10"),
            sample(port = 8443),
            sample(host = "www.example.com"),
            sample(host = null),
        )
        assertTrue(repository.record(session, different))
        assertEquals(different.size, countOf("capture_flow"))
        assertTrue(repository.record(session, different.reversed()))
        assertEquals(different.size, countOf("capture_flow"))
        assertTrue(stored(session).all { it.count == 2L })
        assertEquals(FlowMerge.merge(different + different), stored(session))
    }

    @Test
    fun `写入 - 空的一批也算写进去了，什么都不变`() = runBlocking {
        val session = repository.start(CaptureScope.All)
        assertTrue(repository.record(session, emptyList()))
        assertTrue(repository.recordRows(session, emptyList()))
        assertEquals(0, countOf("capture_flow"))
    }

    @Test
    fun `写入 - 会话不存在、已经结束、已经删掉时不写，返回 false`() = runBlocking {
        assertFalse(repository.record(42, listOf(sample())))

        val ended = repository.start(CaptureScope.All)
        assertTrue(repository.record(ended, listOf(sample())))
        check(repository.end(ended))
        assertFalse(repository.record(ended, listOf(sample(), sample(host = null))))
        assertEquals(FlowMerge.merge(listOf(sample())), stored(ended))

        val deleted = repository.start(CaptureScope.All)
        check(repository.delete(deleted))
        assertFalse(repository.record(deleted, listOf(sample())))
        assertEquals(1, countOf("capture_flow"))
    }

    @Test
    fun `写入 - 加到 Long 的上限为止，不会绕成负数；汇总也一样`() = runBlocking {
        val session = repository.start(CaptureScope.All)
        assertTrue(repository.record(session, listOf(sample(up = Long.MAX_VALUE - 5, down = Long.MAX_VALUE), sample(host = "www.example.org", up = 9, down = 9))))
        assertTrue(repository.record(session, listOf(sample(up = 10, down = 10))))
        val row = stored(session).first { it.host == "example.com" }
        assertEquals(Long.MAX_VALUE, row.bytesUp)
        assertEquals(Long.MAX_VALUE, row.bytesDown)
        assertEquals(2L, row.count)
        val summary = repository.summary(session).first().single()
        assertEquals(Long.MAX_VALUE, summary.bytesUp)
        assertEquals(Long.MAX_VALUE, summary.bytesDown)
        assertEquals(Long.MAX_VALUE, summary.bytes)
    }

    @Test
    fun `写入 - 不知道包名、不知道域名的存成空字符串，读回来还是不知道；空字符串和不知道是同一行`() = runBlocking {
        val session = repository.start(CaptureScope.All)
        assertTrue(repository.record(session, listOf(sample(uid = -1, packageName = null, host = null, address = "2001:db8::1"))))
        val row = db.captureDao().observeFlowsOf(session).first().single()
        assertEquals(listOf("", "", "NONE", "2001:db8::1", -1), listOf(row.packageName, row.host, row.hostSource, row.dstIp, row.uid))
        assertEquals(listOf(MergedFlow(-1, null, FlowProtocol.TCP, ip("2001:db8::1"), 443, null, HostSource.NONE, 100, 1_000, now, now, 1)), stored(session))

        // 调用的地方把"不知道"写成了空字符串: 当成不知道，合到同一行上，不会撞上唯一索引。
        val blank = MergedFlow(-1, "", FlowProtocol.TCP, ip("2001:db8::1"), 443, "", HostSource.DNS, 1, 1, now, now, 1)
        val unknown = MergedFlow(-1, null, FlowProtocol.TCP, ip("2001:db8::1"), 443, null, HostSource.NONE, 2, 2, now, now, 1)
        assertTrue(repository.recordRows(session, listOf(blank, unknown)))
        assertEquals(1, countOf("capture_flow"))
        assertEquals(listOf(MergedFlow(-1, null, FlowProtocol.TCP, ip("2001:db8::1"), 443, null, HostSource.NONE, 103, 1_003, now, now, 3)), stored(session))
    }

    /** 从很少的几种 App、目的、域名里挑，这样随机出来的连接经常落在同一行。 */
    private fun randomSample(random: Random): FlowSample {
        val host = listOf("example.com", "www.example.org", null).random(random)
        val first = random.nextLong(0, 10_000)
        return FlowSample(
            uid = listOf(10_100, 10_200).random(random),
            packageName = listOf(a, b, null).random(random),
            protocol = FlowProtocol.entries.random(random),
            remoteAddress = ip(listOf("192.0.2.1", "198.51.100.2", "2001:db8::3").random(random)),
            remotePort = listOf(53, 443).random(random),
            host = host,
            hostSource = if (host == null) HostSource.NONE else listOf(HostSource.DNS, HostSource.SNI, HostSource.HTTP_HOST).random(random),
            bytesUp = random.nextLong(0, 1_000_000),
            bytesDown = random.nextLong(0, 1_000_000),
            firstSeen = first,
            lastSeen = first + random.nextLong(0, 10_000),
            connections = random.nextInt(0, 4),
        )
    }

    @Test
    fun `写入 - 怎么分批、分几次写，结果都和一次合并全部一样`() = runBlocking {
        repeat(60) { round ->
            val random = Random(round)
            val samples = List(random.nextInt(0, 41)) { randomSample(random) }
            val expected = FlowMerge.merge(samples)

            // 随机切成几批（可以有空的批），一批一批写。
            val batched = repository.start(CaptureScope.All)
            var rest = samples
            while (rest.isNotEmpty()) {
                val size = random.nextInt(0, rest.size + 1)
                assertTrue(repository.record(batched, rest.take(size)))
                rest = rest.drop(size)
            }
            assertEquals("第 $round 轮，分批写", expected, stored(batched))

            // 一条一条写。
            val single = repository.start(CaptureScope.All)
            for (sample in samples.shuffled(random)) assertTrue(repository.record(single, listOf(sample)))
            assertEquals("第 $round 轮，一条一条写", expected, stored(single))

            // 先在内存里合并成行再写，一次写完。
            val once = repository.start(CaptureScope.All)
            assertTrue(repository.recordRows(once, expected))
            assertEquals("第 $round 轮，一次写完", expected, stored(once))

            // 库里的行数就是合并后的行数: 没有重复的行。
            assertEquals(expected.size, db.captureDao().observeFlowsOf(batched).first().size)
        }
        // 每一轮的三次会话互不相干: 上一次的记录没有混进下一次。
        assertEquals(180, repository.sessions.first().size)
    }

    // ---------------------------------------------------------------- 进行中的会话被保留期清理删过行以后

    @Test
    fun `写入 - 一行被保留期清理删掉以后同一个目的又有新连接，重新出现一行，只有删掉之后新增的量`() = runBlocking {
        val cleaner = RetentionCleaner(db, clock = { now })
        val session = repository.start(CaptureScope.All)
        val opened = now
        assertTrue(
            repository.record(
                session,
                listOf(
                    sample(host = "example.com", up = 100, down = 1_000, first = opened, last = opened + 500, connections = 2),
                    sample(host = "www.example.org", up = 7, down = 70, first = opened, last = opened + 500),
                ),
            ),
        )
        val before = repository.flows(session).first()

        // 31 天里 example.com 没有再出现；www.example.org 一直有流量。
        now += 31 * DAY
        assertTrue(repository.record(session, listOf(sample(host = "www.example.org", up = 1, down = 1, first = opened, last = now, connections = 0))))
        assertEquals("example.com 那一行", 1, cleaner.cleanIfDue(RetentionPeriod.DAYS_30))
        assertEquals(listOf("www.example.org"), stored(session).map { it.host })
        assertEquals("会话还在进行", CaptureSession(session, opened, null, CaptureScope.All), repository.session(session).first())

        // 同一个应用又连了 example.com: 写得进去，是新的一行，数字从头算。
        assertTrue(repository.record(session, listOf(sample(host = "example.com", up = 5, down = 50, first = now, last = now + 200))))
        val after = repository.flows(session).first()
        assertEquals(
            listOf(
                MergedFlow(10_001, a, FlowProtocol.TCP, ip("192.0.2.10"), 443, "www.example.org", HostSource.SNI, 8, 71, opened, now, 1),
                MergedFlow(10_001, a, FlowProtocol.TCP, ip("192.0.2.10"), 443, "example.com", HostSource.SNI, 5, 50, now, now + 200, 1),
            ),
            after.map { it.flow },
        )
        assertEquals("没有被删的那一行还是原来那一行", before.single { it.flow.host == "www.example.org" }.id, after.single { it.flow.host == "www.example.org" }.id)
        assertTrue("被删的那一行的编号不再用", after.single { it.flow.host == "example.com" }.id !in before.map { it.id })

        // 之后照常往新的那一行上合并，不会再多出一行。
        assertTrue(repository.record(session, listOf(sample(host = "example.com", up = 1, down = 2, first = now, last = now + 300, connections = 0))))
        assertEquals(2, countOf("capture_flow"))
        assertEquals(MergedFlow(10_001, a, FlowProtocol.TCP, ip("192.0.2.10"), 443, "example.com", HostSource.SNI, 6, 52, now, now + 300, 1), stored(session).single { it.host == "example.com" })
        assertTrue(repository.end(session))
    }

    @Test
    fun `写入 - 一行被保留期清理删掉以后那条一直开着的连接又有流量，重新出现一行，只有新增的字节，不算新的连接`() = runBlocking {
        val cleaner = RetentionCleaner(db, clock = { now })
        val session = repository.start(CaptureScope.All)
        val opened = now
        assertTrue(repository.record(session, listOf(sample(up = 100, down = 1_000, first = opened, last = opened + 500))))

        now += 31 * DAY
        assertEquals(1, cleaner.cleanIfDue(RetentionPeriod.DAYS_30))
        assertEquals(emptyList<MergedFlow>(), stored(session))

        // 抓包那一头补报的是这条连接自上一批以来新增的量: 次数是 0，开始时间还是它当初打开的时间。
        assertTrue(repository.record(session, listOf(sample(up = 3, down = 30, first = opened, last = now, connections = 0))))
        assertEquals(
            listOf(MergedFlow(10_001, a, FlowProtocol.TCP, ip("192.0.2.10"), 443, "example.com", HostSource.SNI, 3, 30, opened, now, 0)),
            stored(session),
        )
        val summary = repository.summary(session).first().single()
        assertEquals("汇总照常算得出来", listOf(0L, 3L, 30L), listOf(summary.connections, summary.bytesUp, summary.bytesDown))
    }

    @Test
    fun `写入 - 保留期清理和写入交替着来，留下的正好是清理之后写进去的`() = runBlocking {
        val cleaner = RetentionCleaner(db, clock = { now })
        val session = repository.start(CaptureScope.All)
        val opened = now
        var expected = emptyList<MergedFlow>()
        repeat(5) { round ->
            // 每一轮一个新的端口（新的一行），再往上一轮的那一行上补一点；最后一轮还往早就被删掉的第一行上补一点。
            val batch = listOf(sample(port = 1_000 + round, up = 10, down = 20, first = now, last = now)) +
                (if (round == 0) emptyList() else listOf(sample(port = 1_000 + round - 1, up = 1, down = 2, first = now, last = now, connections = 0))) +
                (if (round < 4) emptyList() else listOf(sample(port = 1_000, up = 4, down = 8, first = opened, last = now, connections = 0)))
            assertTrue(repository.record(session, batch))
            expected = FlowMerge.mergeRows(expected + FlowMerge.merge(batch))
            now += 20 * DAY
            val cutoff = now - 30 * DAY
            val stale = expected.count { it.lastSeen < cutoff }
            assertEquals("第 $round 轮删掉的行数", stale, cleaner.cleanIfDue(RetentionPeriod.DAYS_30))
            expected = expected.filter { it.lastSeen >= cutoff }
            assertEquals("第 $round 轮", expected, stored(session))
        }
        assertEquals("被删过的第一行重新出现了，只有后来补的量", listOf(4L to 8L), stored(session).filter { it.remotePort == 1_000 }.map { it.bytesUp to it.bytesDown })
    }

    @Test
    fun `写入和保留期清理同时来 - 不卡住，没过期的那一行一个字节不丢，过期的最后都清掉`() {
        // 用存在文件里的库: 和正式的一样，写的一方和清理的一方各在自己的线程上抢同一个写连接。
        val context: Context = ApplicationProvider.getApplicationContext()
        val name = "capture-cleanup-race.db"
        // 测试自己的线程在这里算主线程: 开始会话、最后一次清理和核对都在它上面做。
        val file = Room.databaseBuilder(context, MonitorDatabase::class.java, name).allowMainThreadQueries().build()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val captures = CaptureRepository(file, clock = { now }, dispatcher = Dispatchers.Unconfined)
            val session = runBlocking { captures.start(CaptureScope.All) }
            val base = 1_000 * DAY
            // 清理的时钟在两个相差一天的时刻之间来回跳，每一次都到了该清的时候。两个时刻算出来的保留期起点，下面两种行都不跨着。
            val tick = AtomicLong(0)
            val cleaner = RetentionCleaner(file, clock = { base + (tick.getAndIncrement() % 2) * DAY })
            val rounds = 150
            val go = CountDownLatch(1)
            val writing = pool.submit<Unit> {
                go.await()
                runBlocking {
                    repeat(rounds) {
                        val batch = listOf(
                            sample(host = "example.com", up = 1, down = 2, first = base - 40 * DAY, last = base + DAY),
                            sample(host = "www.example.org", up = 1, down = 1, first = base - 40 * DAY, last = base - 31 * DAY),
                        )
                        check(captures.record(session, batch)) { "会话应该一直在" }
                    }
                }
            }
            val cleaning = pool.submit<Int> {
                go.await()
                (1..rounds).sumOf { checkNotNull(cleaner.cleanIfDue(RetentionPeriod.DAYS_30)) { "每一次都该清" } }
            }
            go.countDown()
            writing.get(60, TimeUnit.SECONDS)
            val deleted = cleaning.get(60, TimeUnit.SECONDS) + checkNotNull(cleaner.cleanIfDue(RetentionPeriod.DAYS_30))

            val left = runBlocking { captures.flows(session).first().map { it.flow } }
            assertEquals(
                listOf(MergedFlow(10_001, a, FlowProtocol.TCP, ip("192.0.2.10"), 443, "example.com", HostSource.SNI, rounds.toLong(), 2L * rounds, base - 40 * DAY, base + DAY, rounds.toLong())),
                left,
            )
            assertTrue("过期的那一行至少被删过一次，最多每写一次删一次: $deleted", deleted in 1..rounds)
            assertFalse(runBlocking { captures.session(session).first()!!.finished })
        } finally {
            pool.shutdownNow()
            file.close()
            context.deleteDatabase(name)
        }
    }

    // ---------------------------------------------------------------- 读

    /** 两次会话: 第一次里 a 连了两个地方、b 连了一个；第二次里 a 又连了其中一个。 */
    private suspend fun twoSessions(): Pair<Long, Long> {
        val first = repository.start(CaptureScope.All)
        check(
            repository.record(
                first,
                listOf(
                    sample(host = "example.com", up = 10, down = 100, first = 1_000_300, last = 1_000_900),
                    sample(host = null, address = "198.51.100.7", port = 53, protocol = FlowProtocol.UDP, up = 1, down = 2, first = 1_000_100, last = 1_000_150),
                    sample(uid = 10_002, packageName = b, host = "www.example.org", address = "2001:db8::2", up = 500, down = 5_000, first = 1_000_200, last = 1_000_800, connections = 3),
                ),
            ),
        )
        now += 10_000
        check(repository.end(first))
        now += 90_000
        val second = repository.start(CaptureScope.Selected(setOf(a)))
        check(repository.record(second, listOf(sample(host = "example.com", up = 3, down = 30, first = 1_100_500, last = 1_100_700))))
        return first to second
    }

    @Test
    fun `一次会话的连接记录 - 只有这一次的，先出现的在前`() = runBlocking {
        val (first, second) = twoSessions()
        val flows = repository.flows(first).first()
        assertEquals(listOf(null, "www.example.org", "example.com"), flows.map { it.flow.host })
        assertTrue(flows.all { it.sessionId == first })
        assertEquals(flows.size, flows.map { it.id }.toSet().size)
        assertEquals(listOf("example.com"), repository.flows(second).first().map { it.flow.host })
    }

    @Test
    fun `一个应用在所有会话里的连接记录 - 最近连过的在前，没有别的应用的`() = runBlocking {
        val (first, second) = twoSessions()
        val flows = repository.flowsOf(a).first()
        assertEquals(listOf(second to "example.com", first to "example.com", first to null), flows.map { it.sessionId to it.flow.host })
        assertTrue(flows.all { it.flow.packageName == a })
        assertEquals(listOf(first to "www.example.org"), repository.flowsOf(b).first().map { it.sessionId to it.flow.host })
        assertEquals(emptyList<CaptureFlow>(), repository.flowsOf("com.example.never").first())
    }

    @Test
    fun `全部会话的连接记录 - 每一条带着它是哪一次的，按会话排在一起；删掉一次以后那一次的就没有了`() = runBlocking {
        val (first, second) = twoSessions()
        val flows = repository.allFlows.first()
        assertEquals(
            listOf(first to null, first to "www.example.org", first to "example.com", second to "example.com"),
            flows.map { it.sessionId to it.flow.host },
        )
        assertEquals(flows.size, flows.map { it.id }.toSet().size)
        // 和一次一次查出来的是同样的内容。
        assertEquals(repository.flows(first).first() + repository.flows(second).first(), flows)

        // 读不懂的行跳过。
        db.captureDao().insertFlows(listOf(CaptureRows.entity(second, FlowMerge.merge(listOf(sample(port = 1))).single()).copy(proto = "SCTP")))
        assertEquals(flows, repository.allFlows.first())

        check(repository.delete(first))
        assertEquals(listOf(second to "example.com"), repository.allFlows.first().map { it.sessionId to it.flow.host })
    }

    @Test
    fun `一次会话按应用汇总 - 每个应用几行、几条连接、多少字节、几个不同的域名`() = runBlocking {
        val (first, second) = twoSessions()
        assertEquals(
            listOf(
                CaptureAppSummary(10_002, b, rows = 1, connections = 3, bytesUp = 500, bytesDown = 5_000, hosts = 1, addresses = 1),
                CaptureAppSummary(10_001, a, rows = 2, connections = 2, bytesUp = 11, bytesDown = 102, hosts = 1, addresses = 2),
            ),
            repository.summary(first).first(),
        )
        assertEquals(
            listOf(CaptureAppSummary(10_001, a, rows = 1, connections = 1, bytesUp = 3, bytesDown = 30, hosts = 1, addresses = 1)),
            repository.summary(second).first(),
        )
    }

    @Test
    fun `读不懂的行跳过 - 别的行照常读出来；往读不懂的那一行上写，用新的盖掉`() = runBlocking {
        val dao = db.captureDao()
        val session = repository.start(CaptureScope.All)
        val good = CaptureRows.entity(session, FlowMerge.merge(listOf(sample())).single())
        dao.insertFlows(
            listOf(
                good,
                good.copy(proto = "SCTP"),
                good.copy(hostSource = "GUESS", dstPort = 1),
                good.copy(dstIp = "not an address", dstPort = 2),
                // 有域名却说没有来源、没有域名却有来源、负数、开始晚于结束: 都不合规矩。
                good.copy(hostSource = "NONE", dstPort = 3),
                good.copy(host = "", dstPort = 4),
                good.copy(bytesUp = -1, dstPort = 5),
                good.copy(bytesDown = -1, dstPort = 6),
                good.copy(count = -1, dstPort = 7),
                good.copy(firstSeen = good.lastSeen + 1, dstPort = 8),
            ),
        )
        assertEquals(listOf(FlowMerge.merge(listOf(sample())).single()), stored(session))
        assertEquals(1, repository.flowsOf(a).first().size)
        assertEquals(1, repository.summary(session).first().single().rows)

        // 范围读不懂的会话也跳过。
        val odd = dao.insertSession(CaptureSessionEntity(startedAt = now, endedAt = now, scope = ""))
        assertEquals(listOf(session), repository.sessions.first().map { it.id })
        assertNull(repository.session(odd).first())

        // 往读不懂的那一行（键一样）上写: 写不出两行，那一行换成新的内容。
        dao.insertFlows(listOf(good.copy(dstPort = 9, bytesUp = -7)))
        assertTrue(repository.record(session, listOf(sample(port = 9, up = 4, down = 5))))
        assertEquals(FlowMerge.merge(listOf(sample(port = 9, up = 4, down = 5))).single(), stored(session).single { it.remotePort == 9 })
        assertEquals(11, countOf("capture_flow"))
    }

    // ---------------------------------------------------------------- 删除

    @Test
    fun `删除一次会话 - 连同它的连接记录；别的会话不动；没有这个会话是 false`() = runBlocking {
        val (first, second) = twoSessions()
        assertTrue(repository.delete(first))
        assertEquals(listOf(second), repository.sessions.first().map { it.id })
        assertNull(repository.session(first).first())
        assertEquals(emptyList<CaptureFlow>(), repository.flows(first).first())
        assertEquals(1, countOf("capture_flow"))
        assertEquals(listOf(second), repository.flowsOf(a).first().map { it.sessionId })
        assertEquals(emptyList<CaptureFlow>(), repository.flowsOf(b).first())

        assertFalse(repository.delete(first))
        assertEquals(1, countOf("capture_session"))

        // 删掉以后新开的会话不会用回旧的编号: 还拿着旧编号的写入方不会写到新的会话里。
        check(repository.delete(second))
        val third = repository.start(CaptureScope.All)
        assertTrue(third > second)
        assertFalse(repository.record(second, listOf(sample())))
    }
}
