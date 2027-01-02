package io.github.handsomevictor.accessmonitor.core.capture

import io.github.handsomevictor.accessmonitor.core.net.CaptureFlow
import io.github.handsomevictor.accessmonitor.core.net.CaptureScope
import io.github.handsomevictor.accessmonitor.core.net.CaptureSession
import io.github.handsomevictor.accessmonitor.core.net.FlowProtocol
import io.github.handsomevictor.accessmonitor.core.net.HostSource
import io.github.handsomevictor.accessmonitor.core.net.IpAddress
import io.github.handsomevictor.accessmonitor.core.net.MergedFlow
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.DAY
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.orNull
import java.math.BigInteger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 把抓包的会话和连接记录整理成界面要画的内容。
 *
 * 例子里的包名、域名、地址都是编的: 包名用 `com.example.*`，域名用保留给示例的，地址用保留给文档的网段。
 */
class CaptureViewsTest {

    private val chat = "com.example.chat"
    private val maps = "com.example.maps"

    private fun ip(text: String): IpAddress = IpAddress.parse(text)!!

    private fun flow(
        host: String? = "example.com",
        packageName: String? = chat,
        session: Long = 1,
        source: HostSource = if (host == null) HostSource.NONE else HostSource.SNI,
        uid: Int = 10_001,
        protocol: FlowProtocol = FlowProtocol.TCP,
        address: String = "192.0.2.10",
        port: Int = 443,
        up: Long = 100,
        down: Long = 1_000,
        first: Long = 1_000,
        last: Long = first,
        count: Long = 1,
        id: Long = 0,
    ) = CaptureFlow(id, session, MergedFlow(uid, packageName, protocol, ip(address), port, host, source, up, down, first, last, count))

    private fun session(id: Long = 1, startedAt: Long = 1_000, endedAt: Long? = 61_000, scope: CaptureScope = CaptureScope.All) =
        CaptureSession(id, startedAt, endedAt, scope)

    // ---------------------------------------------------------------- 会话的概况

    @Test
    fun `一次会话的概况 - 时长、范围、几个应用、几个域名、几个只有地址的、合计`() {
        val flows = listOf(
            flow(host = "example.com", up = 10, down = 100, count = 2),
            flow(host = "example.com", address = "192.0.2.11", up = 1, down = 2, count = 1),
            flow(host = "www.example.org", packageName = maps, up = 5, down = 50, count = 3),
            flow(host = null, packageName = maps, address = "198.51.100.7", up = 7, down = 70, count = 4),
            flow(host = null, packageName = maps, address = "198.51.100.7", port = 80, up = 1, down = 1, count = 1),
            flow(host = null, packageName = maps, address = "2001:db8::10", up = 2, down = 2, count = 1),
        ).map { it.flow }
        val line = CaptureViews.sessionLine(session(id = 7, startedAt = 5_000, endedAt = 1_805_000), flows)
        assertEquals(
            SessionLine(
                id = 7,
                startedAt = 5_000,
                durationMs = 1_800_000,
                selected = null,
                apps = 2,
                unknownOwner = false,
                hosts = 2,
                bareAddresses = 2,
                traffic = Traffic(connections = 12, bytesUp = 26, bytesDown = 225),
            ),
            line,
        )
        assertEquals(251, line.traffic.bytes)
        assertFalse(line.empty)
    }

    @Test
    fun `没有结束时间 - 时长不知道，不当成正在进行；结束早于开始 - 时长是 0`() {
        assertNull(CaptureViews.sessionLine(session(endedAt = null), emptyList()).durationMs)
        assertEquals(0L, CaptureViews.sessionLine(session(startedAt = 9_000, endedAt = 8_000), emptyList()).durationMs)
        assertEquals(0L, CaptureViews.sessionLine(session(startedAt = 9_000, endedAt = 9_000), emptyList()).durationMs)
    }

    @Test
    fun `范围 - 全部应用是 null，选中的写出是哪些`() {
        assertNull(CaptureViews.sessionLine(session(scope = CaptureScope.All), emptyList()).selected)
        assertEquals(setOf(chat, maps), CaptureViews.sessionLine(session(scope = CaptureScope.Selected(setOf(chat, maps))), emptyList()).selected)
    }

    @Test
    fun `认不出是哪个应用的连接不算进应用数，单独标出来；一条都没有才算空`() {
        val unknownOnly = CaptureViews.sessionLine(session(), listOf(flow(packageName = null, uid = -1).flow))
        assertEquals(0, unknownOnly.apps)
        assertTrue(unknownOnly.unknownOwner)
        assertFalse(unknownOnly.empty)

        val none = CaptureViews.sessionLine(session(), emptyList())
        assertTrue(none.empty)
        assertEquals(Traffic.NONE, none.traffic)
        assertEquals(0, none.hosts)
        assertEquals(0, none.bareAddresses)
    }

    @Test
    fun `会话列表 - 新的在前，各算各的，不属于任何一次的记录不算`() {
        val lines = CaptureViews.sessionLines(
            sessions = listOf(session(id = 1, startedAt = 1_000), session(id = 3, startedAt = 9_000), session(id = 2, startedAt = 9_000), session(id = 4, startedAt = 5_000)),
            flows = listOf(
                flow(session = 1, up = 1, down = 1),
                flow(session = 3, host = "www.example.org", up = 10, down = 10),
                flow(session = 3, host = "api.example.net", packageName = maps, up = 20, down = 20),
                flow(session = 99, up = 1_000, down = 1_000),
            ),
        )
        assertEquals(listOf(3L, 2L, 4L, 1L), lines.map { it.id })
        assertEquals(listOf(60L, 0L, 0L, 2L), lines.map { it.traffic.bytes })
        assertEquals(listOf(2, 0, 0, 1), lines.map { it.apps })
        assertEquals(listOf(false, true, true, false), lines.map { it.empty })
        assertTrue(CaptureViews.sessionLines(emptyList(), listOf(flow())).isEmpty())
    }

    // ---------------------------------------------------------------- 一次会话的结果

    @Test
    fun `结果按应用分组 - 流量多的在前，认不出的那一组在最后，别的会话的记录不算`() {
        val result = CaptureViews.result(
            session(id = 1),
            listOf(
                flow(packageName = chat, up = 10, down = 10),
                flow(packageName = maps, up = 500, down = 500),
                // 认不出的这一组流量最多，仍然排在最后。
                flow(packageName = null, uid = -1, up = 9_000, down = 9_000),
                flow(packageName = null, uid = 1_000, host = null, up = 1, down = 1),
                flow(packageName = "com.example.other", session = 2, up = 70_000, down = 70_000),
            ),
        )
        assertEquals(listOf(maps, chat, null), result.apps.map { it.packageName })
        assertEquals(listOf(1_000L, 20L, 18_002L), result.apps.map { it.traffic.bytes })
        assertEquals(2, result.session.apps)
        assertTrue(result.session.unknownOwner)
        assertEquals(19_022L, result.session.traffic.bytes)
        // 认不出的那一组里 UID 不同的也合在一起。
        val unknown = result.apps.last()
        assertEquals(listOf("example.com"), unknown.hosts.map { it.name })
        assertEquals(listOf("192.0.2.10"), unknown.addresses.map { it.name })
    }

    @Test
    fun `包名不知道、UID 是几个应用共用的 - 每个这样的 UID 一组，带着共用它的应用，排在认得出的后面、认不出的前面`() {
        val phone = "com.example.phone"
        val contacts = "com.example.contacts"
        val result = CaptureViews.result(
            session(id = 1),
            listOf(
                flow(packageName = chat, up = 10, down = 10),
                // 共用的两组: 流量多的在前。
                flow(packageName = null, uid = 1_001, host = "sync.example.net", up = 100, down = 100),
                flow(packageName = null, uid = 1_001, host = null, address = "198.51.100.7", up = 5, down = 5),
                flow(packageName = null, uid = 1_000, host = "time.example.net", up = 4_000, down = 4_000),
                // 查不到 UID 的、这个 UID 下面一个应用都查不到的、只查得到一个的: 都归到认不出。
                flow(packageName = null, uid = -1, host = "a.example.org", up = 9_000, down = 9_000),
                flow(packageName = null, uid = 1_051, host = "b.example.org", up = 1, down = 1),
                flow(packageName = null, uid = 10_077, host = "c.example.org", up = 1, down = 1),
            ),
            sharers = mapOf(
                1_001 to listOf(phone, contacts, phone),
                1_000 to listOf("com.example.settings", "com.example.system", "com.example.keys"),
                10_077 to listOf("com.example.alone"),
                // 认得出的应用自己的 UID 在不在这里面都不影响它。
                10_001 to listOf(chat, maps),
            ),
        )
        assertEquals(listOf(chat, null, null, null), result.apps.map { it.packageName })
        assertEquals(listOf(null, 1_000, 1_001, null), result.apps.map { it.sharedUid })
        assertEquals(listOf(false, false, false, true), result.apps.map { it.unknown })
        // 共用它的应用: 按字母排，不重复。
        assertEquals(listOf("com.example.keys", "com.example.settings", "com.example.system"), result.apps[1].sharedBy)
        assertEquals(listOf(contacts, phone), result.apps[2].sharedBy)
        assertEquals(emptyList<String>(), result.apps[0].sharedBy)
        assertEquals(emptyList<String>(), result.apps[3].sharedBy)
        // 每一组里的行照常: 有域名的和只有地址的分开。
        assertEquals(listOf("sync.example.net"), result.apps[2].hosts.map { it.name })
        assertEquals(listOf("198.51.100.7"), result.apps[2].addresses.map { it.name })
        assertEquals(listOf("a.example.org", "b.example.org", "c.example.org"), result.apps[3].hosts.map { it.name })
        assertEquals(18_004L, result.apps[3].traffic.bytes)
        // 概况不变: 共用的不算进"几个应用"。
        assertEquals(1, result.session.apps)
        assertTrue(result.session.unknownOwner)
    }

    @Test
    fun `不给共用的名单 - 包名不知道的全部归到认不出的那一组`() {
        val flows = listOf(flow(packageName = null, uid = 1_000), flow(packageName = null, uid = 1_001, host = "www.example.org"))
        val result = CaptureViews.result(session(), flows)
        assertEquals(1, result.apps.size)
        assertTrue(result.apps.single().unknown)
        assertEquals(result, CaptureViews.result(session(), flows, sharers = mapOf(1_000 to listOf("com.example.only"), 1_001 to emptyList())))
    }

    @Test
    fun `流量一样多的应用按包名排`() {
        val result = CaptureViews.result(session(), listOf(flow(packageName = "com.example.b"), flow(packageName = "com.example.a"), flow(packageName = "com.example.c")))
        assertEquals(listOf("com.example.a", "com.example.b", "com.example.c"), result.apps.map { it.packageName })
    }

    @Test
    fun `同一个域名的几个地址和端口合成一行 - 数量相加，时间取最早和最晚，具体的地址都留着`() {
        val group = CaptureViews.result(
            session(),
            listOf(
                flow(host = "example.com", address = "192.0.2.10", up = 10, down = 100, first = 5_000, last = 6_000, count = 2, source = HostSource.DNS),
                flow(host = "example.com", address = "192.0.2.11", up = 20, down = 2_000, first = 2_000, last = 3_000, count = 3, source = HostSource.SNI),
                flow(host = "example.com", address = "192.0.2.10", port = 80, up = 1, down = 1, first = 7_000, last = 9_000, count = 1, source = HostSource.HTTP_HOST),
                flow(host = "example.com", address = "2001:db8::10", protocol = FlowProtocol.UDP, up = 3, down = 3, first = 4_000, last = 4_000, count = 4, source = HostSource.DNS),
                flow(host = "www.example.org", up = 1, down = 1),
            ),
        ).apps.single()
        assertEquals(listOf("example.com", "www.example.org"), group.hosts.map { it.name })
        assertTrue(group.addresses.isEmpty())
        val line = group.hosts.first()
        assertEquals(Traffic(connections = 10, bytesUp = 34, bytesDown = 2_104), line.traffic)
        assertEquals(2_000L, line.firstSeen)
        assertEquals(9_000L, line.lastSeen)
        // 来源取最直接的。
        assertEquals(HostSource.SNI, line.source)
        assertEquals(
            listOf(
                Endpoint("192.0.2.11", 443, FlowProtocol.TCP, Traffic(3, 20, 2_000), 2_000, 3_000),
                Endpoint("192.0.2.10", 443, FlowProtocol.TCP, Traffic(2, 10, 100), 5_000, 6_000),
                Endpoint("2001:db8::10", 443, FlowProtocol.UDP, Traffic(4, 3, 3), 4_000, 4_000),
                Endpoint("192.0.2.10", 80, FlowProtocol.TCP, Traffic(1, 1, 1), 7_000, 9_000),
            ),
            line.endpoints,
        )
    }

    @Test
    fun `不知道域名的连接单独一组 - 每个地址一行，端口和协议在里面`() {
        val group = CaptureViews.result(
            session(),
            listOf(
                flow(host = "example.com", address = "198.51.100.7", up = 1, down = 1),
                flow(host = null, address = "198.51.100.7", up = 10, down = 10, first = 100, last = 200),
                flow(host = null, address = "198.51.100.7", port = 853, up = 30, down = 30, first = 300, last = 400),
                flow(host = null, address = "203.0.113.5", protocol = FlowProtocol.UDP, up = 500, down = 500),
            ),
        ).apps.single()
        assertEquals(listOf("example.com"), group.hosts.map { it.name })
        assertEquals(listOf("203.0.113.5", "198.51.100.7"), group.addresses.map { it.name })
        val line = group.addresses.last()
        assertEquals(HostSource.NONE, line.source)
        assertEquals(Traffic(connections = 2, bytesUp = 40, bytesDown = 40), line.traffic)
        assertEquals(100L, line.firstSeen)
        assertEquals(400L, line.lastSeen)
        assertEquals(listOf(853, 443), line.endpoints.map { it.port })
        assertEquals(2, CaptureViews.sessionLine(session(), listOf(flow(host = null, address = "198.51.100.7").flow, flow(host = null, address = "203.0.113.5").flow)).bareAddresses)
    }

    @Test
    fun `包名一样、UID 不同的记录算同一个应用，落在同一个地址上的合成一个`() {
        val group = CaptureViews.result(
            session(),
            listOf(flow(uid = 10_001, up = 1, down = 2, count = 1, first = 10, last = 20), flow(uid = 1_010_001, up = 10, down = 20, count = 2, first = 5, last = 15)),
        ).apps.single()
        assertEquals(listOf(Endpoint("192.0.2.10", 443, FlowProtocol.TCP, Traffic(3, 11, 22), 5, 20)), group.hosts.single().endpoints)
    }

    @Test
    fun `一条记录都没有的会话 - 没有分组`() {
        val result = CaptureViews.result(session(), emptyList())
        assertTrue(result.apps.isEmpty())
        assertTrue(result.session.empty)
    }

    @Test
    fun `数量加到 Long 的上限为止，不会绕成负数`() {
        val result = CaptureViews.result(
            session(),
            listOf(
                flow(up = Long.MAX_VALUE - 1, down = Long.MAX_VALUE, count = Long.MAX_VALUE),
                flow(address = "192.0.2.11", up = 5, down = 5, count = 5),
            ),
        )
        val full = Traffic(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE)
        assertEquals(full, result.session.traffic)
        assertEquals(full, result.apps.single().traffic)
        assertEquals(full, result.apps.single().hosts.single().traffic)
        assertEquals(Long.MAX_VALUE, full.bytes)
    }

    // ---------------------------------------------------------------- 一个应用在所有会话里的连接

    @Test
    fun `应用的连接记录 - 几次抓包里的同一个域名合成一行，最近连过的在前，记着最近是哪一次`() {
        val sessions = listOf(session(id = 1, startedAt = 1_000), session(id = 2, startedAt = 50_000), session(id = 3, startedAt = 90_000))
        val connections = CaptureViews.connectionsOf(
            chat,
            listOf(
                flow(session = 1, host = "example.com", up = 1, down = 10, first = 1_100, last = 1_200, count = 1, source = HostSource.DNS),
                flow(session = 2, host = "example.com", address = "192.0.2.11", up = 2, down = 20, first = 50_100, last = 50_900, count = 2, source = HostSource.SNI),
                flow(session = 2, host = "example.com", port = 80, up = 3, down = 30, first = 50_200, last = 50_300, count = 3, source = HostSource.HTTP_HOST),
                flow(session = 3, host = "www.example.org", up = 5, down = 5, first = 90_500, last = 90_600),
                flow(session = 1, host = null, address = "198.51.100.7", up = 7, down = 7, first = 1_300, last = 1_400),
                // 别的应用的不算。
                flow(session = 3, packageName = maps, host = "example.com", up = 900, down = 900, first = 95_000, last = 99_000),
            ),
            sessions,
        )
        assertEquals(3, connections.sessions)
        assertEquals(
            listOf(
                SeenLine("www.example.org", false, HostSource.SNI, Traffic(1, 5, 5), 90_500, 90_600, sessions = 1, lastSessionId = 3, lastSessionStartedAt = 90_000),
                SeenLine("example.com", false, HostSource.SNI, Traffic(6, 6, 60), 1_100, 50_900, sessions = 2, lastSessionId = 2, lastSessionStartedAt = 50_000),
                SeenLine("198.51.100.7", true, HostSource.NONE, Traffic(1, 7, 7), 1_300, 1_400, sessions = 1, lastSessionId = 1, lastSessionStartedAt = 1_000),
            ),
            connections.lines,
        )
    }

    @Test
    fun `应用的连接记录 - 同一刻的按有域名的在前、再按名字；同一刻见到的取编号大的那次；会话读不出来时没有开始时间`() {
        val connections = CaptureViews.connectionsOf(
            chat,
            listOf(
                flow(session = 1, host = "b.example.com", first = 100, last = 500),
                flow(session = 2, host = "b.example.com", first = 100, last = 500),
                flow(session = 1, host = "a.example.com", first = 100, last = 500),
                flow(session = 1, host = null, address = "192.0.2.1", first = 100, last = 500),
            ),
            listOf(session(id = 1, startedAt = 50)),
        )
        assertEquals(listOf("a.example.com", "b.example.com", "192.0.2.1"), connections.lines.map { it.name })
        val b = connections.lines[1]
        assertEquals(2, b.sessions)
        assertEquals(2L, b.lastSessionId)
        assertNull(b.lastSessionStartedAt)
        assertEquals(50L, connections.lines[0].lastSessionStartedAt)
    }

    @Test
    fun `应用的连接记录 - 条数多时先列前几条，其余的数得出来`() {
        val many = (1..12).map { flow(host = "h$it.example.com", first = it * 100L) }
        val connections = CaptureViews.connectionsOf(chat, many, listOf(session()))
        assertEquals(12, connections.lines.size)
        assertEquals(CaptureViews.PREVIEW_LINES, connections.preview.size)
        assertEquals(connections.lines.take(5), connections.preview)
        assertEquals(7, connections.more)
        assertEquals("h12.example.com", connections.preview.first().name)

        val few = CaptureViews.connectionsOf(chat, many.take(3), listOf(session()))
        assertEquals(3, few.preview.size)
        assertEquals(0, few.more)
    }

    @Test
    fun `应用的连接记录 - 没有这个应用的记录`() {
        assertEquals(AppConnections.NONE, CaptureViews.connectionsOf(chat, listOf(flow(packageName = maps), flow(packageName = null)), listOf(session())))
        assertEquals(0, AppConnections.NONE.more)
        assertTrue(AppConnections.NONE.preview.isEmpty())
    }

    // ---------------------------------------------------------------- 开得比保留期还久

    @Test
    fun `开得比保留期还久 - 正好等于保留期的不算，多一毫秒就算`() {
        for (period in RetentionPeriod.entries) {
            val span = period.days * DAY
            assertFalse(CaptureViews.outlastsRetention(session(startedAt = 5_000, endedAt = 5_000 + span - 1), now = 0, period), "$period 差一毫秒")
            assertFalse(CaptureViews.outlastsRetention(session(startedAt = 5_000, endedAt = 5_000 + span), now = 0, period), "$period 正好")
            assertTrue(CaptureViews.outlastsRetention(session(startedAt = 5_000, endedAt = 5_000 + span + 1), now = 0, period), "$period 多一毫秒")
        }
    }

    @Test
    fun `开得比保留期还久 - 还没结束的算到现在，结束了的只看它自己有多长`() {
        val span = 30 * DAY
        val running = session(startedAt = 1_000, endedAt = null)
        assertFalse(CaptureViews.outlastsRetention(running, now = 1_000 + span, RetentionPeriod.DAYS_30))
        assertTrue(CaptureViews.outlastsRetention(running, now = 1_000 + span + 1, RetentionPeriod.DAYS_30))
        // 结束了的: 之后过了多久都不算。
        assertFalse(CaptureViews.outlastsRetention(session(startedAt = 1_000, endedAt = 61_000), now = 1_000 + 400 * DAY, RetentionPeriod.DAYS_30))
    }

    @Test
    fun `开得比保留期还久 - 按现在选的保留期算，选得越长越不容易超过`() {
        val hundredDays = session(startedAt = 0, endedAt = 100 * DAY)
        assertEquals(listOf(true, true, false), RetentionPeriod.entries.map { CaptureViews.outlastsRetention(hundredDays, now = 0, it) })
    }

    @Test
    fun `开得比保留期还久 - 时钟被往回调过（结束或者现在早于开始）不算`() {
        assertFalse(CaptureViews.outlastsRetention(session(startedAt = 500 * DAY, endedAt = 100 * DAY), now = 900 * DAY, RetentionPeriod.DAYS_30))
        assertFalse(CaptureViews.outlastsRetention(session(startedAt = 500 * DAY, endedAt = null), now = 100 * DAY, RetentionPeriod.DAYS_30))
        assertFalse(CaptureViews.outlastsRetention(session(startedAt = 5_000, endedAt = 5_000), now = 0, RetentionPeriod.DAYS_30))
    }

    @Test
    fun `开得比保留期还久 - 时间极大极小时不溢出`() {
        assertTrue(CaptureViews.outlastsRetention(session(startedAt = Long.MIN_VALUE, endedAt = Long.MAX_VALUE), now = 0, RetentionPeriod.DAYS_365))
        assertFalse(CaptureViews.outlastsRetention(session(startedAt = Long.MIN_VALUE, endedAt = Long.MIN_VALUE + 5), now = 0, RetentionPeriod.DAYS_365))
        assertFalse(CaptureViews.outlastsRetention(session(startedAt = Long.MAX_VALUE, endedAt = Long.MIN_VALUE), now = 0, RetentionPeriod.DAYS_30))
    }

    @Test
    fun `开得比保留期还久 - 任意的时间上都等于用大数算的时长超过保留期`() {
        PropTest.forAll(Arb.long(), Arb.long(), Arb.enum<RetentionPeriod>()) { start, stop, period ->
            val expected = BigInteger.valueOf(stop) - BigInteger.valueOf(start) > BigInteger.valueOf(period.days * DAY)
            assertEquals(expected, CaptureViews.outlastsRetention(session(startedAt = start, endedAt = stop), now = start, period))
            assertEquals(expected, CaptureViews.outlastsRetention(session(startedAt = start, endedAt = null), now = stop, period))
        }
    }

    // ---------------------------------------------------------------- 性质

    private val packages = listOf("com.example.one", "com.example.two", "com.example.three", null)
    private val hosts = listOf("example.com", "www.example.org", "api.example.net", null, null)
    private val addresses = listOf("192.0.2.10", "192.0.2.11", "198.51.100.7", "2001:db8::10").map(::ip)

    /** 数量大多很小；偶尔很大，让"加到上限为止"也被走到。 */
    private val anyAmount: Arb<Long> = arbitrary {
        if (Arb.int(0..19).bind() == 0) Arb.long(Long.MAX_VALUE - 10..Long.MAX_VALUE).bind() else Arb.long(0L..5_000L).bind()
    }

    /** 从很少的几种应用、域名、地址里挑，这样随机出来的记录经常落在同一组、同一行。会话编号 1 到 5。 */
    private val anyFlow: Arb<CaptureFlow> = arbitrary {
        val host = Arb.element(hosts).bind()
        val first = Arb.long(0L..10_000L).bind()
        CaptureFlow(
            id = Arb.long(1L..1_000L).bind(),
            sessionId = Arb.long(1L..5L).bind(),
            flow = MergedFlow(
                uid = Arb.element(10_100, 10_200, -1).bind(),
                packageName = Arb.element(packages).bind(),
                protocol = Arb.enum<FlowProtocol>().bind(),
                remoteAddress = Arb.element(addresses).bind(),
                remotePort = Arb.element(443, 80).bind(),
                host = host,
                hostSource = if (host == null) HostSource.NONE else Arb.element(HostSource.SNI, HostSource.HTTP_HOST, HostSource.DNS).bind(),
                bytesUp = anyAmount.bind(),
                bytesDown = anyAmount.bind(),
                firstSeen = first,
                lastSeen = first + Arb.long(0L..5_000L).bind(),
                count = anyAmount.bind(),
            ),
        )
    }

    private val anyFlows: Arb<List<CaptureFlow>> = Arb.list(anyFlow, 0..40)

    /** 编号 1 到 4 的会话里的几个（编号不重复）。编号 5 的记录因此总是"不属于任何一次"。 */
    private val anySessions: Arb<List<CaptureSession>> = arbitrary {
        (1L..4L).filter { Arb.boolean().bind() }.map { id ->
            val started = Arb.long(0L..10_000L).bind()
            CaptureSession(
                id = id,
                startedAt = started,
                endedAt = Arb.long(-1_000L..10_000L).orNull(0.3).bind()?.let { started + it },
                scope = if (Arb.boolean().bind()) CaptureScope.All else CaptureScope.Selected(setOf("com.example.one", "com.example.two").take(Arb.int(1..2).bind()).toSet()),
            )
        }
    }

    private val cap: BigInteger = BigInteger.valueOf(Long.MAX_VALUE)

    /** 一批数加起来，超过 Long 的上限时停在上限。用大数算，和被测的代码不是同一种算法。 */
    private fun capped(values: List<Long>): Long = values.fold(BigInteger.ZERO) { sum, value -> sum + BigInteger.valueOf(value) }.min(cap).toLong()

    private fun trafficOf(flows: List<MergedFlow>) = Traffic(capped(flows.map { it.count }), capped(flows.map { it.bytesUp }), capped(flows.map { it.bytesDown }))

    private fun trafficOfParts(parts: List<Traffic>) = Traffic(capped(parts.map { it.connections }), capped(parts.map { it.bytesUp }), capped(parts.map { it.bytesDown }))

    private fun AppGroup.lines(): List<ConnectionLine> = hosts + addresses

    @Test
    fun `PT-58 会话结果 - 不丢不多，每条记录正好落在一个组的一行的一个地址上，每一层加起来都等于记录的合计`() {
        PropTest.forAll(anyFlows, Arb.long(1L..5L)) { flows, id ->
            val result = CaptureViews.result(session(id = id), flows)
            val own = flows.filter { it.sessionId == id }.map { it.flow }

            // 每条记录正好有一个去处。
            for (flow in own) {
                val places = result.apps.filter { it.packageName == flow.packageName }.flatMap { group ->
                    val lines = if (flow.host == null) group.addresses.filter { it.name == flow.remoteAddress.toString() } else group.hosts.filter { it.name == flow.host }
                    lines.flatMap { line -> line.endpoints.filter { it.address == flow.remoteAddress.toString() && it.port == flow.remotePort && it.protocol == flow.protocol } }
                }
                assertEquals(1, places.size, "这条记录的去处: $flow")
            }
            // 没有多出来的: 组、行、地址的个数正好是记录里不同的那么多。
            assertEquals(own.map { it.packageName }.toSet().size, result.apps.size)
            assertEquals(own.map { Triple(it.packageName, it.host == null, it.host ?: it.remoteAddress.toString()) }.toSet().size, result.apps.sumOf { it.lines().size })
            assertEquals(
                own.map { listOf(it.packageName, it.host, it.remoteAddress.toString(), it.remotePort, it.protocol) }.toSet().size,
                result.apps.sumOf { group -> group.lines().sumOf { it.endpoints.size } },
            )
            // 有域名的行和只有地址的行不混。
            for (group in result.apps) {
                assertTrue(group.hosts.all { it.source != HostSource.NONE })
                assertTrue(group.addresses.all { it.source == HostSource.NONE })
                assertTrue(group.lines().isNotEmpty())
            }

            // 总量守恒: 每一层加起来都等于下面一层的合计，最上面等于全部记录的合计。
            assertEquals(trafficOf(own), result.session.traffic)
            assertEquals(result.session.traffic, trafficOfParts(result.apps.map { it.traffic }))
            for (group in result.apps) {
                assertEquals(trafficOf(own.filter { it.packageName == group.packageName }), group.traffic)
                assertEquals(group.traffic, trafficOfParts(group.lines().map { it.traffic }))
                for (line in group.lines()) {
                    assertEquals(line.traffic, trafficOfParts(line.endpoints.map { it.traffic }))
                    assertEquals(line.firstSeen, line.endpoints.minOf { it.firstSeen })
                    assertEquals(line.lastSeen, line.endpoints.maxOf { it.lastSeen })
                }
            }

            // 顺序: 认不出的那一组在最后，其余流量多的在前；一组里的行也是流量多的在前。
            val named = result.apps.filter { it.packageName != null }
            assertEquals(named, result.apps.take(named.size))
            assertEquals(named.map { it.traffic.bytes }.sortedDescending(), named.map { it.traffic.bytes })
            for (group in result.apps) {
                assertEquals(group.hosts.map { it.traffic.bytes }.sortedDescending(), group.hosts.map { it.traffic.bytes })
                assertEquals(group.addresses.map { it.traffic.bytes }.sortedDescending(), group.addresses.map { it.traffic.bytes })
            }
        }
    }

    /** UID 10100、10200 下面各有 0 到 3 个应用。两个以上才算共用。 */
    private val anySharers: Arb<Map<Int, List<String>>> = arbitrary {
        val names = listOf("com.example.s1", "com.example.s2", "com.example.s3")
        listOf(10_100, 10_200, -1).associateWith { names.shuffled(java.util.Random(Arb.long().bind())).take(Arb.int(0..3).bind()) }
    }

    @Test
    fun `PT-62 共用 UID 的分组 - 知道包名的不受影响，不知道的按 UID 分到共用的组或认不出的组，不丢不多`() {
        PropTest.forAll(anyFlows, anySharers, Arb.long(1L..5L)) { flows, sharers, id ->
            val plain = CaptureViews.result(session(id = id), flows)
            val result = CaptureViews.result(session(id = id), flows, sharers)
            val own = flows.filter { it.sessionId == id }.map { it.flow }
            val shared = sharers.filterValues { it.size >= 2 }.keys

            // 概况和知道包名的那些组，和不给名单时一模一样。
            assertEquals(plain.session, result.session)
            assertEquals(plain.apps.filter { it.packageName != null }, result.apps.filter { it.packageName != null })
            assertTrue(result.apps.filter { it.packageName != null }.all { it.sharedUid == null && it.sharedBy.isEmpty() })

            // 不知道包名的: 每个共用的 UID 正好一组，其余的合成最多一组。
            val nameless = own.filter { it.packageName == null }
            val sharedGroups = result.apps.filter { it.sharedUid != null }
            assertEquals(nameless.map { it.uid }.filter { it in shared }.toSet(), sharedGroups.map { it.sharedUid }.toSet())
            assertEquals(sharedGroups.size, sharedGroups.map { it.sharedUid }.toSet().size)
            assertEquals(if (nameless.any { it.uid !in shared }) 1 else 0, result.apps.count { it.unknown })
            for (group in sharedGroups) {
                assertNull(group.packageName)
                assertEquals(sharers.getValue(group.sharedUid!!).sorted(), group.sharedBy)
                assertEquals(trafficOf(nameless.filter { it.uid == group.sharedUid }), group.traffic)
                assertEquals(group.traffic, trafficOfParts(group.lines().map { it.traffic }))
            }
            result.apps.singleOrNull { it.unknown }?.let { group ->
                assertEquals(trafficOf(nameless.filter { it.uid !in shared }), group.traffic)
                assertTrue(group.sharedBy.isEmpty())
            }

            // 总量守恒，顺序: 认得出的、共用的、认不出的；共用的里流量多的在前。
            assertEquals(result.session.traffic, trafficOfParts(result.apps.map { it.traffic }))
            assertEquals(result.apps.sortedBy { if (it.packageName != null) 0 else if (it.sharedUid != null) 1 else 2 }, result.apps)
            assertEquals(sharedGroups.map { it.traffic.bytes }.sortedDescending(), sharedGroups.map { it.traffic.bytes })
        }
    }

    @Test
    fun `PT-59 抓包记录的整理 - 输入的顺序不影响结果`() {
        PropTest.forAll(anyFlows, anySessions, Arb.long(0L..Long.MAX_VALUE)) { flows, sessions, seed ->
            val shuffledFlows = flows.shuffled(java.util.Random(seed))
            val shuffledSessions = sessions.shuffled(java.util.Random(seed))
            assertEquals(CaptureViews.sessionLines(sessions, flows), CaptureViews.sessionLines(shuffledSessions, shuffledFlows))
            for (session in sessions) {
                assertEquals(CaptureViews.result(session, flows), CaptureViews.result(session, shuffledFlows))
            }
            for (packageName in packages.filterNotNull()) {
                assertEquals(CaptureViews.connectionsOf(packageName, flows, sessions), CaptureViews.connectionsOf(packageName, shuffledFlows, shuffledSessions))
            }
        }
    }

    @Test
    fun `PT-60 应用的连接记录 - 不丢不多，最近连过的在前，标着的那一次抓包确实是最近见到它的那一次`() {
        PropTest.forAll(anyFlows, anySessions, Arb.element(packages.filterNotNull())) { flows, sessions, packageName ->
            val connections = CaptureViews.connectionsOf(packageName, flows, sessions)
            val own = flows.filter { it.flow.packageName == packageName }

            // 每条记录正好落在一行里。
            for (flow in own) {
                val name = flow.flow.host ?: flow.flow.remoteAddress.toString()
                assertEquals(1, connections.lines.count { it.addressOnly == (flow.flow.host == null) && it.name == name }, "这条记录的去处: $flow")
            }
            assertEquals(own.map { (it.flow.host == null) to (it.flow.host ?: it.flow.remoteAddress.toString()) }.toSet().size, connections.lines.size)
            assertEquals(trafficOf(own.map { it.flow }), trafficOfParts(connections.lines.map { it.traffic }))
            assertEquals(own.map { it.sessionId }.toSet().size, connections.sessions)

            assertEquals(connections.lines.map { it.lastSeen }.sortedDescending(), connections.lines.map { it.lastSeen })
            assertEquals(connections.lines, connections.preview + connections.lines.drop(connections.preview.size))
            assertEquals(connections.lines.size, connections.preview.size + connections.more)
            assertTrue(connections.preview.size <= CaptureViews.PREVIEW_LINES)

            for (line in connections.lines) {
                val rows = own.filter { (it.flow.host == null) == line.addressOnly && (it.flow.host ?: it.flow.remoteAddress.toString()) == line.name }
                assertEquals(rows.maxOf { it.flow.lastSeen }, line.lastSeen)
                assertEquals(rows.minOf { it.flow.firstSeen }, line.firstSeen)
                assertEquals(rows.map { it.sessionId }.toSet().size, line.sessions)
                // 标着的那一次里确实有一条记录是在最晚的那一刻见到的，而且没有编号更大的会话也是。
                assertEquals(rows.filter { it.flow.lastSeen == line.lastSeen }.maxOf { it.sessionId }, line.lastSessionId)
                assertEquals(sessions.firstOrNull { it.id == line.lastSessionId }?.startedAt, line.lastSessionStartedAt)
            }
        }
    }

    @Test
    fun `PT-61 会话列表 - 每个会话正好一行，新的在前，每一行的数等于只拿这一次的记录单独算的`() {
        PropTest.forAll(anyFlows, anySessions) { flows, sessions ->
            val lines = CaptureViews.sessionLines(sessions, flows)
            assertEquals(sessions.map { it.id }.toSet(), lines.map { it.id }.toSet())
            assertEquals(sessions.size, lines.size)
            assertEquals(lines.map { it.startedAt }.sortedDescending(), lines.map { it.startedAt })
            for (session in sessions) {
                val own = flows.filter { it.sessionId == session.id }.map { it.flow }
                val line = lines.single { it.id == session.id }
                assertEquals(CaptureViews.sessionLine(session, own), line)
                assertEquals(CaptureViews.result(session, flows).session, line)
                assertEquals(trafficOf(own), line.traffic)
                assertEquals(own.mapNotNull { it.packageName }.toSet().size, line.apps)
                assertEquals(own.mapNotNull { it.host }.toSet().size, line.hosts)
                assertEquals(own.isEmpty(), line.empty)
                assertTrue(line.durationMs == null || line.durationMs >= 0)
                assertEquals(session.endedAt == null, line.durationMs == null)
            }
            // 列表里的合计只算属于这些会话的记录。
            val counted = flows.filter { flow -> sessions.any { it.id == flow.sessionId } }.map { it.flow }
            assertEquals(trafficOf(counted), trafficOfParts(lines.map { it.traffic }))
        }
    }

    // ---------------------------------------------------------------- 结果页的排序

    private fun group(packageName: String?, bytes: Long, connections: Long, sharedUid: Int? = null) = AppGroup(
        packageName = packageName,
        traffic = Traffic(connections, bytesUp = bytes / 2, bytesDown = bytes - bytes / 2),
        hosts = emptyList(),
        addresses = emptyList(),
        sharedUid = sharedUid,
        sharedBy = if (sharedUid == null) emptyList() else listOf("com.example.s1", "com.example.s2"),
    )

    private fun List<AppGroup>.keys(): List<String> = map { it.packageName ?: it.sharedUid?.let { uid -> "uid:$uid" } ?: "?" }

    @Test
    fun `排序 - 按流量从大到小、按连接数从多到少；一样时按包名`() {
        val groups = listOf(
            group("com.example.b", bytes = 500, connections = 2),
            group("com.example.a", bytes = 500, connections = 9),
            group("com.example.c", bytes = 900, connections = 2),
            group("com.example.d", bytes = 100, connections = 30),
        )
        assertEquals(
            listOf("com.example.c", "com.example.a", "com.example.b", "com.example.d"),
            CaptureViews.sortGroups(groups, SessionSort.TRAFFIC).keys(),
        )
        assertEquals(
            listOf("com.example.d", "com.example.a", "com.example.b", "com.example.c"),
            CaptureViews.sortGroups(groups, SessionSort.CONNECTIONS).keys(),
        )
    }

    @Test
    fun `排序 - 按名字，用显示的名称，不分大小写，没有名称的用包名；名称一样时按包名`() {
        val groups = listOf(
            group("com.example.zebra", bytes = 1, connections = 1),
            group("com.example.apple", bytes = 2, connections = 1),
            group("com.example.mango", bytes = 3, connections = 1),
            group("com.example.same2", bytes = 4, connections = 1),
            group("com.example.same1", bytes = 5, connections = 1),
            group("com.example.unnamed", bytes = 6, connections = 1),
        )
        val names = mapOf(
            "com.example.zebra" to "alpha",
            "com.example.apple" to "Zulu",
            "com.example.mango" to "Bravo",
            "com.example.same1" to "Notes",
            "com.example.same2" to "notes",
        )
        assertEquals(
            // alpha、Bravo、com.example.unnamed（用包名排）、Notes 和 notes（名称不分大小写一样，按包名）、Zulu。
            listOf("com.example.zebra", "com.example.mango", "com.example.unnamed", "com.example.same1", "com.example.same2", "com.example.apple"),
            CaptureViews.sortGroups(groups, SessionSort.NAME, names).keys(),
        )
        // 不给名称时全部按包名。
        assertEquals(
            groups.map { it.packageName }.sortedBy { it },
            CaptureViews.sortGroups(groups, SessionSort.NAME).map { it.packageName },
        )
    }

    @Test
    fun `排序 - 按名字用给的排序规则比名称`() {
        val groups = listOf(group("com.example.a", 1, 1), group("com.example.b", 2, 1), group("com.example.c", 3, 1))
        val names = mapOf("com.example.a" to "bb", "com.example.b" to "a", "com.example.c" to "ccc")
        // 这里的规则是"短的在前"。
        val byLength = compareBy<String> { it.length }
        assertEquals(
            listOf("com.example.b", "com.example.a", "com.example.c"),
            CaptureViews.sortGroups(groups, SessionSort.NAME, names, byLength).keys(),
        )
    }

    @Test
    fun `排序 - 哪一种排法，都是认得出的应用在前，共用的在后，认不出的在最后`() {
        val groups = listOf(
            group(null, bytes = 9_000, connections = 90),
            group(null, bytes = 8_000, connections = 80, sharedUid = 10_200),
            group(null, bytes = 7_000, connections = 95, sharedUid = 10_100),
            group("com.example.b", bytes = 10, connections = 1),
            group("com.example.a", bytes = 20, connections = 2),
        )
        assertEquals(listOf("com.example.a", "com.example.b", "uid:10200", "uid:10100", "?"), CaptureViews.sortGroups(groups, SessionSort.TRAFFIC).keys())
        assertEquals(listOf("com.example.a", "com.example.b", "uid:10100", "uid:10200", "?"), CaptureViews.sortGroups(groups, SessionSort.CONNECTIONS).keys())
        // 共用的那些组没有一个名称可比: 按名字排时它们照流量排。
        assertEquals(listOf("com.example.a", "com.example.b", "uid:10200", "uid:10100", "?"), CaptureViews.sortGroups(groups, SessionSort.NAME).keys())
    }

    @Test
    fun `排序 - 按流量就是结果原来的顺序`() {
        val flows = listOf(
            flow(packageName = chat, up = 10, down = 10),
            flow(packageName = maps, up = 500, down = 500),
            flow(packageName = null, uid = -1, up = 9_000, down = 9_000),
        )
        val result = CaptureViews.result(session(), flows)
        assertEquals(listOf(maps, chat, null), result.apps.map { it.packageName })
        assertEquals(result.apps, CaptureViews.sortGroups(result.apps.reversed(), SessionSort.TRAFFIC))
    }

    private val anyNames: Arb<Map<String, String>> = arbitrary {
        val labels = listOf("Chat", "chat", "Maps", "地图", "Zebra", "")
        packages.filterNotNull().filter { Arb.boolean().bind() }.associateWith { Arb.element(labels).bind() }
    }

    @Test
    fun `PT-65 结果页的排序 - 只换顺序不增不减；输入的顺序不影响结果；三段的先后不变；每一段里符合选的排法`() {
        PropTest.forAll(anyFlows, anySharers, anyNames) { flows, sharers, names ->
            val groups = CaptureViews.result(session(id = 1), flows, sharers).apps
            fun rank(group: AppGroup) = if (group.packageName != null) 0 else if (group.sharedUid != null) 1 else 2
            for (sort in SessionSort.entries) {
                val sorted = CaptureViews.sortGroups(groups, sort, names)
                assertEquals(groups.toSet(), sorted.toSet())
                assertEquals(groups.size, sorted.size)
                assertEquals(sorted, CaptureViews.sortGroups(groups.reversed(), sort, names))
                assertEquals(sorted, CaptureViews.sortGroups(sorted, sort, names))
                assertEquals(sorted.sortedBy(::rank), sorted)
                val known = sorted.filter { it.packageName != null }
                when (sort) {
                    SessionSort.TRAFFIC -> assertEquals(known.map { it.traffic.bytes }.sortedDescending(), known.map { it.traffic.bytes })
                    SessionSort.CONNECTIONS -> assertEquals(known.map { it.traffic.connections }.sortedDescending(), known.map { it.traffic.connections })
                    SessionSort.NAME -> {
                        val shown = known.map { group -> names[group.packageName]?.ifBlank { null } ?: group.packageName!! }
                        assertEquals(shown.sortedWith(String.CASE_INSENSITIVE_ORDER), shown)
                    }
                }
            }
            // 按流量的排法和结果原来的顺序是同一个。
            assertEquals(groups, CaptureViews.sortGroups(groups, SessionSort.TRAFFIC, names))
        }
    }

    // ---------------------------------------------------------------- 范围: 全部应用，除了指定的

    @Test
    fun `范围 - 除了指定的应用，写出没有抓哪些；别的两种没有这一项`() {
        val line = CaptureViews.sessionLine(session(scope = CaptureScope.AllExcept(setOf(chat, maps))), emptyList())
        assertEquals(setOf(chat, maps), line.excluded)
        assertNull(line.selected)
        assertNull(CaptureViews.sessionLine(session(scope = CaptureScope.All), emptyList()).excluded)
        assertNull(CaptureViews.sessionLine(session(scope = CaptureScope.Selected(setOf(chat))), emptyList()).excluded)
    }
}
