package io.github.handsomevictor.accessmonitor.capture

import io.github.handsomevictor.accessmonitor.core.net.FlowMerge
import io.github.handsomevictor.accessmonitor.core.net.FlowProtocol
import io.github.handsomevictor.accessmonitor.core.net.HostSource
import io.github.handsomevictor.accessmonitor.core.net.IpAddress
import io.github.handsomevictor.accessmonitor.core.net.MergedFlow
import io.github.handsomevictor.accessmonitor.core.net.Sniffed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress

/** 记录的汇总: 什么时候上报、报什么、怎么和域名查询对上、什么时候该写库。 */
class FlowRecorderTest {

    private var wall = 1_000_000L
    private var now = 0L
    private var dirtyCalls = 0
    private val dns = DnsCache()
    private val remote = byteArrayOf(192.toByte(), 0, 2, 10)
    private val other = byteArrayOf(198.toByte(), 51, 100, 20)

    private val recorder = FlowRecorder(
        wallClock = { wall },
        clock = { now },
        dns = dns,
        tunV4 = byteArrayOf(10, 0, 0, 2),
        tunV6 = null,
        // 归属由测试自己给（模拟"在另一个线程上查"）: 登记以后归属是"还没查到"。
        owners = { _, _, _, _ -> },
        onDirty = { dirtyCalls++ },
        flushDelayMs = 5_000,
        settleMs = 10_000,
    )

    private fun ip(bytes: ByteArray): IpAddress = IpAddress.of(bytes)!!

    /** 登记一条归属还没查到的流。 */
    private fun open(protocol: FlowProtocol = FlowProtocol.TCP, to: ByteArray = remote, port: Int = 443): LiveFlow =
        recorder.opened(protocol, to, 40000, port).also { assertNull(it.owner) }

    private fun LiveFlow.owned(uid: Int, name: String?): LiveFlow = apply { ownerFound(Owner(uid, name)) }

    private fun single(rows: List<MergedFlow>): MergedFlow {
        assertEquals("应该正好一行: $rows", 1, rows.size)
        return rows.single()
    }

    @Test
    fun `一条普通的连接 - 归属和域名都有了才上报，报的是这段时间新增的量`() {
        val flow = open().owned(10123, "com.example.app")
        flow.sniffed(Sniffed.Found("example.com", HostSource.SNI))
        flow.addUp(300)
        wall += 40
        flow.addDown(5_000)
        val first = single(recorder.collect(final = false))
        assertEquals(
            MergedFlow(
                uid = 10123, packageName = "com.example.app", protocol = FlowProtocol.TCP, remoteAddress = ip(remote), remotePort = 443,
                host = "example.com", hostSource = HostSource.SNI, bytesUp = 300, bytesDown = 5_000,
                firstSeen = 1_000_000, lastSeen = 1_000_040, count = 1,
            ),
            first,
        )
        // 没有新的字节: 没有东西要报。
        assertEquals(emptyList<MergedFlow>(), recorder.collect(final = false))

        // 又来了一些: 只报新增的，次数是 0（同一条连接）。
        wall += 60_000
        flow.addUp(20)
        flow.addDown(700)
        val second = single(recorder.collect(final = false))
        assertEquals(20L, second.bytesUp)
        assertEquals(700L, second.bytesDown)
        assertEquals(0L, second.count)
        assertEquals(1_000_000L, second.firstSeen)
        assertEquals(1_060_040L, second.lastSeen)

        // 结束时一个新字节都没有: 不再报，流从表里拿掉。
        flow.close()
        assertEquals(emptyList<MergedFlow>(), recorder.collect(final = false))
        assertEquals(0, recorder.liveCount)

        // 分两批报的合起来，和一次报完是同一行。
        val total = single(FlowMerge.mergeRows(listOf(first, second)))
        assertEquals(320L, total.bytesUp)
        assertEquals(5_700L, total.bytesDown)
        assertEquals(1L, total.count)
    }

    @Test
    fun `一个字节都没发的连接也算一次`() {
        open().owned(10123, "com.example.app").apply {
            sniffed(Sniffed.NotMatched)
            close()
        }
        val row = single(recorder.collect(final = false))
        assertEquals(1L, row.count)
        assertEquals(0L, row.bytesUp)
        assertEquals(0L, row.bytesDown)
        assertEquals(row.firstSeen, row.lastSeen)
        assertEquals(0, recorder.liveCount)
    }

    @Test
    fun `归属还没查到、域名还没看出来 - 先不报，免得同一条连接记成两行`() {
        val flow = open()
        flow.addUp(100)
        assertEquals(emptyList<MergedFlow>(), recorder.collect(final = false))
        // 归属有了，域名还没有结论。
        flow.ownerFound(Owner(10123, "com.example.app"))
        assertEquals(emptyList<MergedFlow>(), recorder.collect(final = false))
        // 域名有了结论（这里是"不是认识的协议"）: 上报，字节数一个不少。
        flow.sniffed(Sniffed.NotMatched)
        val row = single(recorder.collect(final = false))
        assertEquals("com.example.app", row.packageName)
        assertNull(row.host)
        assertEquals(HostSource.NONE, row.hostSource)
        assertEquals(100L, row.bytesUp)
        assertEquals(1L, row.count)
    }

    @Test
    fun `等不到就不等了 - 开了够久的流按现在知道的定下来，之后才看出来的域名不用`() {
        val flow = open()
        flow.addUp(10)
        now = 9_999
        assertEquals(emptyList<MergedFlow>(), recorder.collect(final = false))
        now = 10_000
        val first = single(recorder.collect(final = false))
        assertEquals(FlowRecorder.UNKNOWN_UID, first.uid)
        assertNull(first.packageName)
        assertNull(first.host)

        // 定了以后归属和域名才来: 键不变，后面的量还是记在原来那一行上。
        flow.ownerFound(Owner(10123, "com.example.app"))
        flow.sniffed(Sniffed.Found("example.com", HostSource.SNI))
        flow.addUp(5)
        val second = single(recorder.collect(final = false))
        assertEquals(FlowRecorder.UNKNOWN_UID, second.uid)
        assertNull(second.packageName)
        assertNull(second.host)
        assertEquals(5L, second.bytesUp)
        assertEquals(0L, second.count)
        assertEquals(1, FlowMerge.mergeRows(listOf(first, second)).size)
    }

    @Test
    fun `结束了的流不用等 - 马上按现在知道的定下来`() {
        val flow = open()
        flow.addUp(10)
        flow.close()
        val row = single(recorder.collect(final = false))
        assertEquals(FlowRecorder.UNKNOWN_UID, row.uid)
        assertEquals(10L, row.bytesUp)
        assertEquals(0, recorder.liveCount)
    }

    @Test
    fun `抓包结束时的最后一次 - 不等，全部取完`() {
        val waiting = open(port = 1)
        waiting.addUp(7)
        val settled = open(port = 2).owned(10123, "com.example.app")
        settled.sniffed(Sniffed.NoHost)
        settled.addDown(9)
        val rows = recorder.collect(final = true)
        assertEquals(2, rows.size)
        assertEquals(7L, rows.first { it.remotePort == 1 }.bytesUp)
        assertEquals(9L, rows.first { it.remotePort == 2 }.bytesDown)
        // 再来一次没有新东西。
        assertEquals(emptyList<MergedFlow>(), recorder.collect(final = true))
    }

    @Test
    fun `域名的来源 - 连接自己说的优先；没说就看是不是域名查询的结果，标成推断的`() {
        dns.put(ip(remote), "inferred.example", UidSource { 10123 })
        // TLS 握手里说了域名。
        val tls = open(port = 1).owned(10123, "com.example.app")
        tls.sniffed(Sniffed.Found("said.example", HostSource.SNI))
        // 明文 HTTP 里说了域名。
        val http = open(port = 2).owned(10123, "com.example.app")
        http.sniffed(Sniffed.Found("plain.example", HostSource.HTTP_HOST))
        // 是 TLS 但没带域名: 用推断的。
        val silent = open(port = 3).owned(10123, "com.example.app")
        silent.sniffed(Sniffed.NoHost)
        // 连的地址没有查询过: 只有地址。
        val bare = open(to = other, port = 4).owned(10123, "com.example.app")
        bare.sniffed(Sniffed.NotMatched)
        // UDP 不会自己说域名，一登记就算"说完了"。
        val udp = open(FlowProtocol.UDP, port = 5).owned(10123, "com.example.app")

        val rows = recorder.collect(final = false).associateBy { it.remotePort }
        assertEquals("said.example" to HostSource.SNI, rows.getValue(1).let { it.host to it.hostSource })
        assertEquals("plain.example" to HostSource.HTTP_HOST, rows.getValue(2).let { it.host to it.hostSource })
        assertEquals("inferred.example" to HostSource.DNS, rows.getValue(3).let { it.host to it.hostSource })
        assertEquals(null to HostSource.NONE, rows.getValue(4).let { it.host to it.hostSource })
        assertEquals("inferred.example" to HostSource.DNS, rows.getValue(5).let { it.host to it.hostSource })
        assertEquals(Sniffed.NotMatched, udp.sniffed)
    }

    @Test
    fun `推断域名时看的是这条连接自己的 UID 查到过什么`() {
        dns.put(ip(remote), "mine.example", UidSource { 10001 })
        dns.put(ip(remote), "theirs.example", UidSource { 10002 })
        val mine = open(port = 1).owned(10001, "com.example.one")
        mine.sniffed(Sniffed.NotMatched)
        val stranger = open(port = 2).owned(10009, "com.example.nine")
        stranger.sniffed(Sniffed.NotMatched)
        val rows = recorder.collect(final = false).associateBy { it.remotePort }
        assertEquals("mine.example", rows.getValue(1).host)
        // 自己没查过的: 用最近的那个，来源一样标成推断的。
        assertEquals("theirs.example", rows.getValue(2).host)
        assertEquals(HostSource.DNS, rows.getValue(2).hostSource)
    }

    @Test
    fun `同一个应用到同一个地方的几条连接合成一行，次数相加；别的应用、别的域名各是一行`() {
        repeat(3) {
            open().owned(10123, "com.example.app").apply {
                sniffed(Sniffed.Found("example.com", HostSource.SNI))
                addUp(10)
                addDown(100)
                close()
            }
        }
        open().owned(10456, "com.example.other").apply {
            sniffed(Sniffed.Found("example.com", HostSource.SNI))
            close()
        }
        open().owned(10123, "com.example.app").apply {
            sniffed(Sniffed.Found("cdn.example.com", HostSource.SNI))
            close()
        }
        val rows = recorder.collect(final = false)
        assertEquals(3, rows.size)
        val merged = rows.first { it.packageName == "com.example.app" && it.host == "example.com" }
        assertEquals(3L, merged.count)
        assertEquals(30L, merged.bytesUp)
        assertEquals(300L, merged.bytesDown)
    }

    @Test
    fun `共用 UID 的连接 - UID 照记，包名不知道，各个 UID 各是一行`() {
        open().owned(1000, null).apply { sniffed(Sniffed.NotMatched); close() }
        open().owned(FlowRecorder.UNKNOWN_UID, null).apply { sniffed(Sniffed.NotMatched); close() }
        val rows = recorder.collect(final = false)
        assertEquals(setOf(1000 to null, FlowRecorder.UNKNOWN_UID to null), rows.map { it.uid to it.packageName }.toSet())
    }

    @Test
    fun `墙上的时间被往回调 - 结束不早于开始`() {
        val flow = open().owned(10123, "com.example.app")
        flow.sniffed(Sniffed.NotMatched)
        wall -= 500_000
        flow.addUp(1)
        val row = single(recorder.collect(final = false))
        assertEquals(1_000_000L, row.firstSeen)
        assertEquals(1_000_000L, row.lastSeen)
    }

    // ---------------------------------------------------------------- 什么时候该写库

    @Test
    fun `没有流量 - 没有要写的，谁都不叫醒`() {
        assertEquals(LoopSchedule.NOTHING_DUE, recorder.flushDueAtMs())
        assertEquals(0, dirtyCalls)
        assertEquals(emptyList<MergedFlow>(), recorder.collect(final = false))
        assertEquals(LoopSchedule.NOTHING_DUE, recorder.flushDueAtMs())
    }

    @Test
    fun `有了新东西 - 从第一件算起攒一小段，只叫醒一次；取走以后又回到没有要写的`() {
        now = 1_000
        val flow = open().owned(10123, "com.example.app")
        flow.sniffed(Sniffed.NotMatched)
        assertEquals(1, dirtyCalls)
        assertEquals(6_000L, recorder.flushDueAtMs())
        // 这段时间里再来多少字节，到期的时间都不往后推，也不再叫醒。
        now = 3_000
        flow.addUp(10)
        flow.addDown(10)
        assertEquals(1, dirtyCalls)
        assertEquals(6_000L, recorder.flushDueAtMs())

        now = 6_000
        assertEquals(1, recorder.collect(final = false).size)
        assertEquals(LoopSchedule.NOTHING_DUE, recorder.flushDueAtMs())

        // 之后又有新的: 重新算，重新叫醒。
        now = 20_000
        flow.addDown(1)
        assertEquals(2, dirtyCalls)
        assertEquals(25_000L, recorder.flushDueAtMs())
        // 连接结束也算有新东西。
        assertEquals(1, recorder.collect(final = false).size)
        now = 30_000
        flow.close()
        assertEquals(3, dirtyCalls)
        assertEquals(35_000L, recorder.flushDueAtMs())
    }

    @Test
    fun `还有没定下来的流 - 过一小段再来一次，不用等下一个包`() {
        val flow = open()
        flow.addUp(1)
        assertEquals(1, dirtyCalls)
        now = 5_000
        assertEquals(emptyList<MergedFlow>(), recorder.collect(final = false))
        // 没取到东西，但是还有一条在等: 又定了一次。
        assertEquals(2, dirtyCalls)
        assertEquals(10_000L, recorder.flushDueAtMs())
        now = 10_000
        assertEquals(1, recorder.collect(final = false).size)
        assertEquals(LoopSchedule.NOTHING_DUE, recorder.flushDueAtMs())
        assertEquals(2, dirtyCalls)
    }

    @Test
    fun `地址的长度不对 - 不登记`() {
        assertTrue(runCatching { recorder.opened(FlowProtocol.TCP, ByteArray(5), 1, 2) }.isFailure)
        assertTrue(runCatching { recorder.opened(FlowProtocol.UDP, remote, 1, 2, ByteArray(5)) }.isFailure)
        assertEquals(0, recorder.liveCount)
    }

    @Test
    fun `记下来的地址和应用连的地址不一样 - 记的是实际转发到的那个，问归属用的是应用连的那个`() {
        // 发给虚拟域名服务器的查询: 应用连的是虚拟地址（IPv4），实际转发到的是真实的服务器（这里是 IPv6 的）。
        val virtual = byteArrayOf(10, 0, 0, 3)
        val real = ByteArray(16).also {
            it[0] = 0x20
            it[1] = 0x01
            it[2] = 0x0d
            it[3] = 0xb8.toByte()
            it[15] = 0x53
        }
        val asked = ArrayList<Pair<InetSocketAddress, InetSocketAddress>>()
        val recorder = FlowRecorder(
            wallClock = { wall },
            clock = { now },
            dns = dns,
            tunV4 = byteArrayOf(10, 0, 0, 2),
            // 网卡上没有配 IPv6: 本机一头的地址要按应用连的那个地址（IPv4）取，不能按记下来的那个取。
            tunV6 = null,
            owners = { flow, _, local, remote ->
                asked += local to remote
                flow.ownerFound(Owner(1051, null))
            },
        )
        val flow = recorder.opened(FlowProtocol.UDP, virtual, 40000, 53, real)
        flow.addUp(40)
        flow.addDown(120)
        flow.close()

        val (local, target) = asked.single()
        assertEquals(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(10, 0, 0, 2)), 40000), local)
        assertEquals(InetSocketAddress(InetAddress.getByAddress(virtual), 53), target)

        val row = single(recorder.collect(final = true))
        assertEquals(ip(real), row.remoteAddress)
        assertEquals("2001:db8::53", row.remoteAddress.toString())
        assertEquals(53, row.remotePort)
        assertEquals(1051, row.uid)
        assertEquals(40L, row.bytesUp)
        assertEquals(120L, row.bytesDown)
    }
}
