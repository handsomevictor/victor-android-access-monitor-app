package io.github.handsomevictor.accessmonitor.core.net

import io.github.handsomevictor.accessmonitor.core.net.NetSamples.ip
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.set
import io.kotest.property.arbitrary.string
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 抓包存下来的东西: 范围怎么存成文字，连接记录怎么按 App 汇总。 */
class CaptureRecordsTest {

    // ---------------------------------------------------------------- 范围

    @Test
    fun `范围存成文字 - 全部是一个星号，选中的是排好序用逗号连起来的包名`() {
        assertEquals("*", CaptureScope.encode(CaptureScope.All))
        assertEquals("com.example.a", CaptureScope.encode(CaptureScope.Selected(setOf("com.example.a"))))
        assertEquals(
            "com.example.a,com.example.b,com.example.c",
            CaptureScope.encode(CaptureScope.Selected(linkedSetOf("com.example.c", "com.example.a", "com.example.b"))),
        )
    }

    @Test
    fun `范围读回来 - 和存的时候一样；重复的包名只算一个`() {
        assertEquals(CaptureScope.All, CaptureScope.decode("*"))
        assertEquals(CaptureScope.Selected(setOf("com.example.a")), CaptureScope.decode("com.example.a"))
        assertEquals(CaptureScope.Selected(setOf("com.example.a", "com.example.b")), CaptureScope.decode("com.example.b,com.example.a"))
        assertEquals(CaptureScope.Selected(setOf("com.example.a")), CaptureScope.decode("com.example.a,com.example.a"))
    }

    @Test
    fun `读不懂的范围是 null，不抛异常`() {
        for (text in listOf("", ",", "com.example.a,", ",com.example.a", "com.example.a,,com.example.b", "**", "*,com.example.a", "com.example.a, com.example.b", "com example")) {
            assertNull(CaptureScope.decode(text), text)
        }
    }

    @Test
    fun `选中的范围至少一个 App，包名里不能有存不了的字符`() {
        assertThrows(IllegalArgumentException::class.java) { CaptureScope.Selected(emptySet()) }
        for (name in listOf("", "com.example.a,com.example.b", "*", "com.example.*", "com example", "com.example.a\n")) {
            assertThrows(IllegalArgumentException::class.java, { CaptureScope.Selected(setOf("com.example.ok", name)) }, name)
        }
    }

    @Test
    fun `任意范围存了再读回来不变；任意文字读的时候不抛异常，读得懂的再存一次、再读回来不变`() {
        val names = Arb.element("com.example.a", "com.example.b", "com.example.c_d", "org.example.e1", "example")
        PropTest.forAll(Arb.set(names, 0..5), Arb.element(false, true)) { packages, except ->
            val scope = when {
                packages.isEmpty() -> CaptureScope.All
                except -> CaptureScope.AllExcept(packages)
                else -> CaptureScope.Selected(packages)
            }
            assertEquals(scope, CaptureScope.decode(CaptureScope.encode(scope)))
        }
        PropTest.forAll(Arb.string(0..40)) { text ->
            val scope = CaptureScope.decode(text)
            if (scope != null) assertEquals(scope, CaptureScope.decode(CaptureScope.encode(scope)))
        }
    }

    // ---------------------------------------------------------------- 范围: 全部应用，除了指定的

    @Test
    fun `除了指定的应用 - 存成星号、减号，后面是排好序用逗号连起来的包名；读回来一样`() {
        assertEquals("*-com.example.a", CaptureScope.encode(CaptureScope.AllExcept(setOf("com.example.a"))))
        assertEquals(
            "*-com.example.a,com.example.b,com.example.c",
            CaptureScope.encode(CaptureScope.AllExcept(linkedSetOf("com.example.c", "com.example.a", "com.example.b"))),
        )
        assertEquals(CaptureScope.AllExcept(setOf("com.example.a")), CaptureScope.decode("*-com.example.a"))
        assertEquals(CaptureScope.AllExcept(setOf("com.example.a", "com.example.b")), CaptureScope.decode("*-com.example.b,com.example.a"))
        assertEquals(CaptureScope.AllExcept(setOf("com.example.a")), CaptureScope.decode("*-com.example.a,com.example.a"))
    }

    @Test
    fun `除了指定的应用 - 至少一个，包名里不能有存不了的字符；读不懂的是 null`() {
        assertThrows(IllegalArgumentException::class.java) { CaptureScope.AllExcept(emptySet()) }
        for (name in listOf("", "com.example.a,com.example.b", "*", "com.example.*", "com example", "com.example.a\n")) {
            assertThrows(IllegalArgumentException::class.java, { CaptureScope.AllExcept(setOf("com.example.ok", name)) }, name)
        }
        for (text in listOf("*-", "*-,", "*-com.example.a,", "*-,com.example.a", "*-com.example.a,,com.example.b", "*-*", "*-com.example.a,*", "*-com example", "**-com.example.a", "-*", "*- com.example.a")) {
            assertNull(CaptureScope.decode(text), text)
        }
    }

    @Test
    fun `三种范围互不相等，存成的文字也互不相同`() {
        val packages = setOf("com.example.a", "com.example.b")
        val scopes = listOf(CaptureScope.All, CaptureScope.Selected(packages), CaptureScope.AllExcept(packages))
        assertEquals(3, scopes.toSet().size)
        assertEquals(3, scopes.map(CaptureScope::encode).toSet().size)
    }

    /** 加"除了指定的应用"之前的读法: 只有"全部"和选中的清单两种。库里已经存着的文字都是照它写的。 */
    private fun decodeBefore(text: String): CaptureScope? {
        if (text == "*") return CaptureScope.All
        val names = text.split(',')
        if (!names.all { name -> name.isNotEmpty() && name.none { it == ',' || it == '*' || it.isWhitespace() } }) return null
        return CaptureScope.Selected(names.toSet())
    }

    @Test
    fun `PT-64 库里已经存着的旧文字 - 读出来和以前一样`() {
        assertEquals(CaptureScope.All, CaptureScope.decode("*"))
        assertEquals(CaptureScope.Selected(setOf("com.example.a")), CaptureScope.decode("com.example.a"))
        assertEquals(CaptureScope.Selected(setOf("com.example.a", "org.example.b_c")), CaptureScope.decode("com.example.a,org.example.b_c"))
        // 带减号的名字以前就读得懂，现在还是选中的清单，不会被当成"除了"。
        assertEquals(CaptureScope.Selected(setOf("-com.example.a")), CaptureScope.decode("-com.example.a"))
        assertEquals(CaptureScope.Selected(setOf("a-b", "-")), CaptureScope.decode("a-b,-"))

        // 以前存得出来的每一种文字（"全部"，或者任意几个包名的清单）。
        val names = Arb.element("com.example.a", "com.example.b", "com.example.c_d", "org.example.e1", "example", "a-b", "-x")
        PropTest.forAll(Arb.set(names, 0..6)) { packages ->
            val stored = if (packages.isEmpty()) "*" else packages.sorted().joinToString(",")
            val before = decodeBefore(stored)
            assertEquals(if (packages.isEmpty()) CaptureScope.All else CaptureScope.Selected(packages), before)
            assertEquals(before, CaptureScope.decode(stored))
        }
        // 任意文字: 以前读得懂的，现在读出来一样；现在多读懂的只有以"星号、减号"开头的。
        val pieces = Arb.list(Arb.element("com.example.a", "b", ",", "*", "-", " ", "*-", "x.y"), 0..6)
        PropTest.forAll(pieces) { parts ->
            val text = parts.joinToString("")
            val before = decodeBefore(text)
            val now = CaptureScope.decode(text)
            if (before != null) assertEquals(before, now, text)
            if (before == null && now != null) {
                assertTrue(text.startsWith("*-"), text)
                assertTrue(now is CaptureScope.AllExcept, text)
            }
        }
    }

    @Test
    fun `一次抓包 - 有结束时间才算结束了`() {
        assertFalse(CaptureSession(1, startedAt = 1_000, endedAt = null, scope = CaptureScope.All).finished)
        assertTrue(CaptureSession(1, startedAt = 1_000, endedAt = 1_000, scope = CaptureScope.All).finished)
    }

    // ---------------------------------------------------------------- 按 App 汇总

    private fun row(
        uid: Int = 10100,
        packageName: String? = "com.example.one",
        address: String = "192.0.2.10",
        port: Int = 443,
        host: String? = "example.com",
        up: Long = 100,
        down: Long = 1000,
        count: Long = 1,
        protocol: FlowProtocol = FlowProtocol.TCP,
    ) = MergedFlow(uid, packageName, protocol, ip(address), port, host, if (host == null) HostSource.NONE else HostSource.SNI, up, down, 1_000, 2_000, count)

    @Test
    fun `每个 App 一行 - 行数、连接数、字节数相加，域名和地址数的是不同的`() {
        val summary = CaptureSummary.byApp(
            listOf(
                row(host = "example.com", up = 1, down = 10, count = 2),
                // 同一个域名换了端口、换了地址: 域名还是一个，地址是两个。
                row(host = "example.com", port = 80, up = 2, down = 20, count = 1),
                row(host = "example.com", address = "192.0.2.11", up = 4, down = 40, count = 1),
                row(host = "www.example.org", address = "2001:db8::1", up = 8, down = 80, count = 5),
                // 只有 IP 的: 不算域名，地址照算。
                row(host = null, address = "198.51.100.7", up = 16, down = 160, count = 1, protocol = FlowProtocol.UDP),
                row(uid = 10200, packageName = "com.example.two", host = null, up = 1, down = 1, count = 1),
            ),
        )
        assertEquals(
            listOf(
                CaptureAppSummary(10100, "com.example.one", rows = 5, connections = 10, bytesUp = 31, bytesDown = 310, hosts = 2, addresses = 4),
                CaptureAppSummary(10200, "com.example.two", rows = 1, connections = 1, bytesUp = 1, bytesDown = 1, hosts = 0, addresses = 1),
            ),
            summary,
        )
        assertEquals(341, summary.first().bytes)
    }

    @Test
    fun `UID 和包名都一样才是同一个 App；流量多的排前面，一样多时按包名，不知道包名的排最后，再按 UID`() {
        val summary = CaptureSummary.byApp(
            listOf(
                row(uid = 10300, packageName = null, up = 5, down = 5),
                row(uid = 10200, packageName = null, up = 5, down = 5),
                row(uid = 10100, packageName = "com.example.b", up = 5, down = 5),
                row(uid = 10100, packageName = "com.example.a", up = 5, down = 5),
                row(uid = 10400, packageName = "com.example.a", up = 5, down = 5),
                row(uid = -1, packageName = null, up = 50, down = 50),
            ),
        )
        assertEquals(
            listOf(-1 to null, 10100 to "com.example.a", 10400 to "com.example.a", 10100 to "com.example.b", 10200 to null, 10300 to null),
            summary.map { it.uid to it.packageName },
        )
    }

    @Test
    fun `没有记录就没有行；加到 Long 的上限为止，不会绕成负数`() {
        assertTrue(CaptureSummary.byApp(emptyList()).isEmpty())
        val full = CaptureSummary.byApp(
            listOf(
                row(host = "a.example.com", up = Long.MAX_VALUE, down = Long.MAX_VALUE - 1, count = Long.MAX_VALUE),
                row(host = "b.example.com", up = 1, down = 5, count = 1),
            ),
        ).single()
        assertEquals(Long.MAX_VALUE, full.bytesUp)
        assertEquals(Long.MAX_VALUE, full.bytesDown)
        assertEquals(Long.MAX_VALUE, full.connections)
        assertEquals(Long.MAX_VALUE, full.bytes)
    }

    private val anyRow: Arb<MergedFlow> = arbitrary {
        row(
            uid = Arb.element(10100, 10200, -1).bind(),
            packageName = Arb.element("com.example.one", "com.example.two", null).bind(),
            address = Arb.element("192.0.2.1", "198.51.100.2", "2001:db8::3").bind(),
            port = Arb.element(53, 443).bind(),
            host = Arb.element("example.com", "www.example.org", null).bind(),
            up = Arb.long(0L..1_000_000L).bind(),
            down = Arb.long(0L..1_000_000L).bind(),
            count = Arb.long(0L..5L).bind(),
        )
    }

    @Test
    fun `汇总不丢也不多 - 各项的总和和原来的记录一样，每个 App 只有一行，和输入的顺序无关`() {
        PropTest.forAll(Arb.list(anyRow, 0..40), Arb.int(0..Int.MAX_VALUE)) { rows, seed ->
            val summary = CaptureSummary.byApp(rows)
            assertEquals(rows.size, summary.sumOf { it.rows })
            assertEquals(rows.sumOf { it.count }, summary.sumOf { it.connections })
            assertEquals(rows.sumOf { it.bytesUp }, summary.sumOf { it.bytesUp })
            assertEquals(rows.sumOf { it.bytesDown }, summary.sumOf { it.bytesDown })
            assertEquals(rows.map { it.uid to it.packageName }.toSet(), summary.map { it.uid to it.packageName }.toSet())
            assertEquals(summary.size, summary.map { it.uid to it.packageName }.toSet().size)
            for (app in summary) {
                val own = rows.filter { it.uid == app.uid && it.packageName == app.packageName }
                assertEquals(own.mapNotNull { it.host }.toSet().size, app.hosts)
                assertEquals(own.map { it.remoteAddress }.toSet().size, app.addresses)
                assertTrue(app.hosts <= app.rows && app.addresses in 1..app.rows)
            }
            assertEquals(summary.map { it.bytes }.sortedDescending(), summary.map { it.bytes })
            assertEquals(summary, CaptureSummary.byApp(rows.shuffled(kotlin.random.Random(seed))))
        }
    }
}
