package io.github.handsomevictor.accessmonitor.core.net

import io.github.handsomevictor.accessmonitor.core.net.NetSamples.ip
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 把连接合并成行。 */
class FlowMergeTest {

    private fun sample(
        host: String? = "example.com",
        source: HostSource = if (host == null) HostSource.NONE else HostSource.SNI,
        uid: Int = 10123,
        packageName: String? = "com.example.app",
        protocol: FlowProtocol = FlowProtocol.TCP,
        address: String = "192.0.2.10",
        port: Int = 443,
        up: Long = 100,
        down: Long = 1000,
        first: Long = 1_000,
        last: Long = 2_000,
        connections: Int = 1,
    ) = FlowSample(uid, packageName, protocol, ip(address), port, host, source, up, down, first, last, connections)

    @Test
    fun `同一个 App、同一个目的、同一个域名的连接合成一行 - 字节数和次数相加，时间取最早和最晚`() {
        val rows = FlowMerge.merge(
            listOf(
                sample(up = 100, down = 1000, first = 5_000, last = 6_000),
                sample(up = 20, down = 300, first = 1_000, last = 1_500),
                sample(up = 3, down = 40, first = 7_000, last = 9_000),
            ),
        )
        assertEquals(
            listOf(
                MergedFlow(
                    uid = 10123,
                    packageName = "com.example.app",
                    protocol = FlowProtocol.TCP,
                    remoteAddress = ip("192.0.2.10"),
                    remotePort = 443,
                    host = "example.com",
                    hostSource = HostSource.SNI,
                    bytesUp = 123,
                    bytesDown = 1340,
                    firstSeen = 1_000,
                    lastSeen = 9_000,
                    count = 3,
                ),
            ),
            rows,
        )
    }

    @Test
    fun `App、协议、地址、端口、域名有一样不同就是不同的行`() {
        val base = sample()
        val different = listOf(
            sample(uid = 10124),
            sample(packageName = "com.example.other"),
            sample(packageName = null),
            sample(protocol = FlowProtocol.UDP),
            sample(address = "192.0.2.11"),
            sample(address = "2001:db8::10"),
            sample(port = 8443),
            sample(host = "www.example.com"),
            sample(host = null),
        )
        assertEquals(1 + different.size, FlowMerge.merge(different + base).size)
        // 每一种再来一份，行数不变，次数都是 2。
        val twice = FlowMerge.merge(different + base + different + base)
        assertEquals(1 + different.size, twice.size)
        assertTrue(twice.all { it.count == 2L })
    }

    @Test
    fun `域名一样、来源不同的合成一行，来源取更直接的`() {
        fun merged(vararg sources: HostSource): HostSource =
            FlowMerge.merge(sources.map { sample(source = it) }).single().hostSource
        assertEquals(HostSource.SNI, merged(HostSource.DNS, HostSource.SNI))
        assertEquals(HostSource.SNI, merged(HostSource.SNI, HostSource.DNS, HostSource.HTTP_HOST))
        assertEquals(HostSource.HTTP_HOST, merged(HostSource.DNS, HostSource.HTTP_HOST, HostSource.DNS))
        assertEquals(HostSource.DNS, merged(HostSource.DNS, HostSource.DNS))
        // 没有域名的那一行来源是 NONE，不和有域名的混在一起。
        val rows = FlowMerge.merge(listOf(sample(host = null), sample(source = HostSource.DNS)))
        assertEquals(setOf(HostSource.NONE, HostSource.DNS), rows.map { it.hostSource }.toSet())

        for (a in HostSource.entries) {
            for (b in HostSource.entries) {
                val picked = FlowMerge.stronger(a, b)
                assertTrue(picked == a || picked == b)
                assertEquals(picked, FlowMerge.stronger(b, a))
            }
            assertEquals(a, FlowMerge.stronger(a, HostSource.NONE))
            assertEquals(HostSource.SNI, FlowMerge.stronger(a, HostSource.SNI))
        }
    }

    @Test
    fun `同一条连接补报新增的字节数时次数是 0 - 不重复算`() {
        val rows = FlowMerge.merge(
            listOf(
                sample(up = 10, down = 20, first = 1_000, last = 1_000, connections = 1),
                sample(up = 5, down = 500, first = 1_000, last = 3_000, connections = 0),
                sample(up = 0, down = 700, first = 1_000, last = 4_000, connections = 0),
            ),
        ).single()
        assertEquals(1, rows.count)
        assertEquals(15, rows.bytesUp)
        assertEquals(1220, rows.bytesDown)
        assertEquals(4_000, rows.lastSeen)
        // 一份里有好几条连接的（已经合并过的）。
        assertEquals(8, FlowMerge.merge(listOf(sample(connections = 5), sample(connections = 3))).single().count)
    }

    @Test
    fun `加到 Long 的上限为止，不会绕成负数`() {
        val row = FlowMerge.merge(
            listOf(
                sample(up = Long.MAX_VALUE - 5, down = Long.MAX_VALUE),
                sample(up = 10, down = Long.MAX_VALUE),
                sample(up = 1, down = 1),
            ),
        ).single()
        assertEquals(Long.MAX_VALUE, row.bytesUp)
        assertEquals(Long.MAX_VALUE, row.bytesDown)
        assertEquals(3, row.count)
    }

    @Test
    fun `边抓边记 - 一份一份加上去和一起合并一样`() {
        val samples = listOf(
            sample(source = HostSource.DNS, up = 1, down = 2, first = 300, last = 400),
            sample(source = HostSource.SNI, up = 10, down = 20, first = 100, last = 200, connections = 0),
            sample(source = HostSource.DNS, up = 100, down = 200, first = 500, last = 900),
        )
        var row: MergedFlow? = null
        for (s in samples) row = FlowMerge.add(row, s)
        assertEquals(FlowMerge.merge(samples).single(), row)
        assertEquals(HostSource.SNI, row!!.hostSource)
        assertEquals(100, row.firstSeen)
        assertEquals(900, row.lastSeen)
    }

    @Test
    fun `没有连接就没有行；行按最早出现的时间排`() {
        assertTrue(FlowMerge.merge(emptyList()).isEmpty())
        val rows = FlowMerge.merge(
            listOf(
                sample(host = "c.example.com", first = 300, last = 300),
                sample(host = "a.example.com", first = 200, last = 900),
                sample(host = "b.example.com", first = 100, last = 100),
                // 时间一样的: 按 UID、包名、协议、地址、端口、域名排，没有包名、没有域名的排前面。
                sample(host = "z.example.com", first = 400, last = 400, uid = 10200),
                sample(host = "z.example.com", first = 400, last = 400, uid = 10100, packageName = null),
                sample(host = "z.example.com", first = 400, last = 400, uid = 10100),
                sample(host = "z.example.com", first = 400, last = 400, uid = 10100, protocol = FlowProtocol.UDP),
                sample(host = "z.example.com", first = 400, last = 400, uid = 10100, port = 80),
                sample(host = null, first = 400, last = 400, uid = 10100, port = 80),
            ),
        )
        assertEquals(
            listOf(
                "10123 b.example.com TCP 443",
                "10123 a.example.com TCP 443",
                "10123 c.example.com TCP 443",
                "10100/- z.example.com TCP 443",
                "10100 null TCP 80",
                "10100 z.example.com TCP 80",
                "10100 z.example.com TCP 443",
                "10100 z.example.com UDP 443",
                "10200 z.example.com TCP 443",
            ),
            rows.map { "${it.uid}${if (it.packageName == null) "/-" else ""} ${it.host} ${it.protocol} ${it.remotePort}" },
        )
    }

    @Test
    fun `一份连接的内容不合理 - 构造时就拒绝`() {
        assertThrows(IllegalArgumentException::class.java) { sample(host = null, source = HostSource.DNS) }
        assertThrows(IllegalArgumentException::class.java) { sample(host = "example.com", source = HostSource.NONE) }
        assertThrows(IllegalArgumentException::class.java) { sample(up = -1) }
        assertThrows(IllegalArgumentException::class.java) { sample(down = -1) }
        assertThrows(IllegalArgumentException::class.java) { sample(connections = -1) }
        assertThrows(IllegalArgumentException::class.java) { sample(first = 2_000, last = 1_999) }
        // 开始和结束是同一刻、字节数是 0、UID 查不到（-1）都可以。
        sample(up = 0, down = 0, first = 5, last = 5, uid = -1, packageName = null, connections = 0)
    }

    private fun row(
        host: String? = "example.com",
        source: HostSource = if (host == null) HostSource.NONE else HostSource.SNI,
        up: Long = 100,
        down: Long = 1000,
        first: Long = 1_000,
        last: Long = 2_000,
        count: Long = 1,
    ) = MergedFlow(10123, "com.example.app", FlowProtocol.TCP, ip("192.0.2.10"), 443, host, source, up, down, first, last, count)

    @Test
    fun `合并以后的一行内容不合理 - 构造时就拒绝`() {
        assertThrows(IllegalArgumentException::class.java) { row(host = null, source = HostSource.SNI) }
        assertThrows(IllegalArgumentException::class.java) { row(host = "example.com", source = HostSource.NONE) }
        assertThrows(IllegalArgumentException::class.java) { row(up = -1) }
        assertThrows(IllegalArgumentException::class.java) { row(down = -1) }
        assertThrows(IllegalArgumentException::class.java) { row(count = -1) }
        assertThrows(IllegalArgumentException::class.java) { row(first = 2_000, last = 1_999) }
        row(host = null, up = 0, down = 0, first = 5, last = 5, count = 0)
    }

    @Test
    fun `同一行的两份合成一份 - 数量相加到上限为止，时间取最早和最晚，来源取更直接的`() {
        val combined = FlowMerge.combine(
            row(source = HostSource.DNS, up = 1, down = 2, first = 300, last = 400, count = 2),
            row(source = HostSource.SNI, up = 10, down = 20, first = 100, last = 350, count = 3),
        )
        assertEquals(row(source = HostSource.SNI, up = 11, down = 22, first = 100, last = 400, count = 5), combined)

        val full = FlowMerge.combine(
            row(up = Long.MAX_VALUE - 1, down = Long.MAX_VALUE, count = Long.MAX_VALUE),
            row(up = 5, down = 5, count = 5),
        )
        assertEquals(Long.MAX_VALUE, full.bytesUp)
        assertEquals(Long.MAX_VALUE, full.bytesDown)
        assertEquals(Long.MAX_VALUE, full.count)
    }

    @Test
    fun `合并过的行再合并 - 键一样的合成一行，别的不动`() {
        val rows = FlowMerge.mergeRows(
            listOf(
                row(host = "b.example.com", first = 500, last = 600),
                row(host = "a.example.com", first = 300, last = 400, count = 2),
                row(host = "a.example.com", first = 100, last = 200, count = 3),
                row(host = null, first = 700, last = 800),
            ),
        )
        assertEquals(listOf("a.example.com", "b.example.com", null), rows.map { it.host })
        assertEquals(row(host = "a.example.com", up = 200, down = 2000, first = 100, last = 400, count = 5), rows.first())
        assertTrue(FlowMerge.mergeRows(emptyList()).isEmpty())
    }

    // ---------------------------------------------------------------- 性质

    /** 从很少的几种 App、目的、域名里挑，这样随机出来的连接经常落在同一行。 */
    private val anySample: Arb<FlowSample> = arbitrary {
        val host = Arb.element("example.com", "www.example.org", null).bind()
        val first = Arb.long(0L..10_000L).bind()
        FlowSample(
            uid = Arb.element(10100, 10200).bind(),
            packageName = Arb.element("com.example.one", "com.example.two", null).bind(),
            protocol = Arb.element(FlowProtocol.TCP, FlowProtocol.UDP).bind(),
            remoteAddress = ip(Arb.element("192.0.2.1", "198.51.100.2", "2001:db8::3").bind()),
            remotePort = Arb.element(53, 443).bind(),
            host = host,
            hostSource = if (host == null) HostSource.NONE else Arb.element(HostSource.DNS, HostSource.SNI, HostSource.HTTP_HOST).bind(),
            bytesUp = Arb.long(0L..1_000_000L).bind(),
            bytesDown = Arb.long(0L..1_000_000L).bind(),
            firstSeen = first,
            lastSeen = first + Arb.long(0L..10_000L).bind(),
            connections = Arb.int(0..3).bind(),
        )
    }

    @Test
    fun `合并不丢也不多 - 字节数、次数的总和不变，时间的范围不变，行不重复`() {
        PropTest.forAll(Arb.list(anySample, 0..40)) { samples ->
            val rows = FlowMerge.merge(samples)
            assertEquals(samples.sumOf { it.bytesUp }, rows.sumOf { it.bytesUp })
            assertEquals(samples.sumOf { it.bytesDown }, rows.sumOf { it.bytesDown })
            assertEquals(samples.sumOf { it.connections.toLong() }, rows.sumOf { it.count })
            assertEquals(samples.minOfOrNull { it.firstSeen }, rows.minOfOrNull { it.firstSeen })
            assertEquals(samples.maxOfOrNull { it.lastSeen }, rows.maxOfOrNull { it.lastSeen })

            fun key(uid: Int, name: String?, protocol: FlowProtocol, address: IpAddress, port: Int, host: String?) =
                listOf(uid, name, protocol, address, port, host)
            val rowKeys = rows.map { key(it.uid, it.packageName, it.protocol, it.remoteAddress, it.remotePort, it.host) }
            assertEquals(rowKeys.size, rowKeys.toSet().size)
            assertEquals(
                samples.map { key(it.uid, it.packageName, it.protocol, it.remoteAddress, it.remotePort, it.host) }.toSet(),
                rowKeys.toSet(),
            )
            for (row in rows) {
                assertTrue(row.firstSeen <= row.lastSeen)
                assertEquals(row.host == null, row.hostSource == HostSource.NONE)
            }
            assertEquals(rows.sortedBy { it.firstSeen }.map { it.firstSeen }, rows.map { it.firstSeen })
        }
    }

    @Test
    fun `结果和输入的顺序无关；先合并一部分再合并剩下的也一样`() {
        PropTest.forAll(Arb.list(anySample, 0..40), Arb.int(0..Int.MAX_VALUE), Arb.int(0..40)) { samples, seed, cut ->
            val expected = FlowMerge.merge(samples)
            assertEquals(expected, FlowMerge.merge(samples.shuffled(kotlin.random.Random(seed))))
            assertEquals(expected, FlowMerge.merge(samples.reversed()))

            // 先合并前一半，把结果当成一份份的连接再和后一半合并。
            val head = FlowMerge.merge(samples.take(cut)).map {
                FlowSample(
                    it.uid, it.packageName, it.protocol, it.remoteAddress, it.remotePort, it.host, it.hostSource,
                    it.bytesUp, it.bytesDown, it.firstSeen, it.lastSeen, it.count.toInt(),
                )
            }
            assertEquals(expected, FlowMerge.merge(head + samples.drop(cut)))
        }
    }

    @Test
    fun `分几批合并再把结果合起来 - 和一次合并全部一样，不管怎么分批、批里重不重复`() {
        PropTest.forAll(Arb.list(anySample, 0..40), Arb.list(Arb.int(0..40), 0..5)) { samples, cuts ->
            val expected = FlowMerge.merge(samples)
            // 在 cuts 给的位置切成几批（可以有空的批）。
            val bounds = (cuts.map { minOf(it, samples.size) } + listOf(0, samples.size)).sorted()
            val batches = bounds.zipWithNext { from, to -> samples.subList(from, to) }
            assertEquals(expected, FlowMerge.mergeRows(batches.flatMap { FlowMerge.merge(it) }))

            // 一行一行加上去（数据库里已有的那一行加上新的一批）也一样。
            var rows = emptyList<MergedFlow>()
            for (batch in batches) rows = FlowMerge.mergeRows(rows + FlowMerge.merge(batch))
            assertEquals(expected, rows)

            // 已经合并好的再合并一次不变。
            assertEquals(expected, FlowMerge.mergeRows(expected))
        }
    }
}
