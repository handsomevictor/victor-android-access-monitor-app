package io.github.handsomevictor.accessmonitor.core.net

import io.github.handsomevictor.accessmonitor.core.net.NetSamples.ascii
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.hex
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** 从明文 HTTP 请求里取 Host，以及两种协议一起试的 [HostSniffer]。 */
class HttpHostSnifferTest {

    private fun sniff(text: String, maxBytes: Int = HttpHostSniffer.DEFAULT_MAX_BYTES): Sniffed {
        val bytes = text.toByteArray(Charsets.ISO_8859_1)
        return HttpHostSniffer(maxBytes).feed(bytes, 0, bytes.size)
    }

    private fun found(host: String): Sniffed = Sniffed.Found(host, HostSource.HTTP_HOST)

    private fun sniffInPieces(sniffer: StreamSniffer, stream: ByteArray, cuts: List<Int>): Sniffed {
        var last: Sniffed = Sniffed.NeedMore
        for (piece in NetSamples.split(stream, cuts)) {
            val padded = ByteArray(2) { 0x47 } + piece + ByteArray(3) { 0x0a }
            last = sniffer.feed(padded, 2, piece.size)
            assertSame(last, sniffer.result)
        }
        return last
    }

    // ---------------------------------------------------------------- 取到 Host

    @Test
    fun `普通的请求 - 取到 Host`() {
        assertEquals(found("example.com"), sniff("GET / HTTP/1.1\r\nHost: example.com\r\nAccept: */*\r\n\r\n"))
        // Host 不在第一个头。
        assertEquals(
            found("www.example.org"),
            sniff("POST /submit?x=1 HTTP/1.1\r\nUser-Agent: test\r\nContent-Length: 3\r\nHost: www.example.org\r\n\r\nabc"),
        )
        // Host 那一行到了就够了，不用等空行。
        assertEquals(found("example.com"), sniff("GET / HTTP/1.1\r\nHost: example.com\r\n"))
    }

    @Test
    fun `常见的方法都认，HTTP 1_0 也认`() {
        for (method in listOf("GET", "POST", "HEAD", "PUT", "DELETE", "OPTIONS", "PATCH", "CONNECT", "TRACE")) {
            assertEquals(found("example.com"), sniff("$method /x HTTP/1.1\r\nHost: example.com\r\n\r\n"), method)
        }
        assertEquals(found("example.com"), sniff("GET /x HTTP/1.0\r\nHost: example.com\r\n\r\n"))
        assertEquals(found("example.com"), sniff("CONNECT example.com:443 HTTP/1.1\r\nHost: example.com:443\r\n\r\n"))
        assertEquals(found("example.com"), sniff("OPTIONS * HTTP/1.1\r\nHost: example.com\r\n\r\n"))
    }

    @Test
    fun `头的名字不分大小写；值两边的空白、后面的端口、末尾的点都去掉；域名变小写`() {
        for (line in listOf(
            "Host: example.com",
            "host: example.com",
            "HOST:example.com",
            "hOsT:   example.com  ",
            "Host:\texample.com\t",
            "Host: example.com:8080",
            "Host: example.com:",
            "Host: EXAMPLE.Com",
            "Host: example.com.",
            "Host: example.com.:80",
        )) {
            assertEquals(found("example.com"), sniff("GET / HTTP/1.1\r\n$line\r\n\r\n"), line)
        }
    }

    @Test
    fun `行尾只有换行、没有回车的也认`() {
        assertEquals(found("example.com"), sniff("GET / HTTP/1.1\nHost: example.com\n\n"))
        assertEquals(found("example.com"), sniff("GET / HTTP/1.1\r\nX: 1\nHost: example.com\r\n"))
    }

    @Test
    fun `有两个 Host 头时取第一个；名字只是以 host 开头的别的头不算`() {
        assertEquals(found("first.example.com"), sniff("GET / HTTP/1.1\r\nHost: first.example.com\r\nHost: second.example.com\r\n\r\n"))
        assertEquals(found("example.com"), sniff("GET / HTTP/1.1\r\nHostess: other.example.net\r\nX-Host: x.example.net\r\nHost: example.com\r\n\r\n"))
        // 冒号前面有空格的不是合法的头，不当成 Host。
        assertSame(Sniffed.NoHost, sniff("GET / HTTP/1.1\r\nHost : example.com\r\n\r\n"))
    }

    // ---------------------------------------------------------------- 没有 Host

    @Test
    fun `到空行都没有 Host - 是 HTTP 但没有域名`() {
        assertSame(Sniffed.NoHost, sniff("GET / HTTP/1.0\r\n\r\n"))
        assertSame(Sniffed.NoHost, sniff("GET / HTTP/1.1\r\nAccept: */*\r\nUser-Agent: test\r\n\r\n"))
        assertSame(Sniffed.NoHost, sniff("GET / HTTP/1.1\n\n"))
        // 请求行里写了完整的地址但没有 Host 头: 不从请求行里取。
        assertSame(Sniffed.NoHost, sniff("GET example.com/index HTTP/1.1\r\n\r\n"))
    }

    @Test
    fun `Host 写的不是域名 - 当作没有`() {
        for (value in listOf(
            "",
            "   ",
            "192.0.2.1",
            "192.0.2.1:8080",
            "[2001:db8::1]",
            "[2001:db8::1]:8080",
            "2001:db8::1",
            "example.com:80a",
            "exa mple.com",
            "example..com",
            ".example.com",
            // 非 ASCII 的字节（这里是 0xE9）。
            "\u00e9xample.com",
            "a".repeat(64) + ".example.com",
            "a.".repeat(127) + "com",
        )) {
            assertSame(Sniffed.NoHost, sniff("GET / HTTP/1.1\r\nHost: $value\r\n\r\n"), "Host: $value")
        }
    }

    // ---------------------------------------------------------------- 不是 HTTP

    @Test
    fun `开头不是认识的方法 - 第一个对不上的字节一到就说不是`() {
        fun firstVerdict(text: String): Pair<Int, Sniffed> {
            val bytes = text.toByteArray(Charsets.ISO_8859_1)
            val sniffer = HttpHostSniffer()
            for (i in bytes.indices) {
                val verdict = sniffer.feed(bytes, i, 1)
                if (verdict !== Sniffed.NeedMore) return i to verdict
            }
            return bytes.size to sniffer.result
        }
        assertEquals(0 to Sniffed.NotMatched, firstVerdict("\u0016\u0003\u0001"))
        assertEquals(0 to Sniffed.NotMatched, firstVerdict("SSH-2.0-test\r\n"))
        assertEquals(0 to Sniffed.NotMatched, firstVerdict("get / HTTP/1.1\r\n"))
        assertEquals(2 to Sniffed.NotMatched, firstVerdict("GEX / HTTP/1.1\r\n"))
        assertEquals(3 to Sniffed.NotMatched, firstVerdict("GETX / HTTP/1.1\r\n"))
        assertEquals(3 to Sniffed.NotMatched, firstVerdict("GET\n"))
        assertEquals(1 to Sniffed.NotMatched, firstVerdict("PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n"))
        // 方法是对的，后面还没到: 还要更多。
        assertEquals(4 to Sniffed.NeedMore, firstVerdict("GET "))
        assertEquals(2 to Sniffed.NeedMore, firstVerdict("DE"))
        assertEquals(0 to Sniffed.NeedMore, firstVerdict(""))
    }

    @Test
    fun `第一行不是合法的请求行 - 不是`() {
        assertSame(Sniffed.NotMatched, sniff("GET / HTTP/2.0\r\nHost: example.com\r\n\r\n"))
        assertSame(Sniffed.NotMatched, sniff("GET /\r\nHost: example.com\r\n\r\n"))
        assertSame(Sniffed.NotMatched, sniff("GET  HTTP/1.1\r\nHost: example.com\r\n\r\n"))
        assertSame(Sniffed.NotMatched, sniff("GET / http/1.1\r\nHost: example.com\r\n\r\n"))
        assertSame(Sniffed.NotMatched, sniff("GET / HTTP/1.1 \r\nHost: example.com\r\n\r\n"))
        assertSame(Sniffed.NotMatched, sniff("GET / HTTP/1.1\r\r\nHost: example.com\r\n\r\n"))
        assertSame(Sniffed.NotMatched, sniff("\r\nGET / HTTP/1.1\r\nHost: example.com\r\n\r\n"))
        // 请求行里有不可见的字节、非 ASCII 的字节。
        assertSame(Sniffed.NotMatched, sniff("GET /\u0000 HTTP/1.1\r\n"))
        assertSame(Sniffed.NotMatched, sniff("GET /\u00e9"))
        assertSame(Sniffed.NotMatched, sniff("GET /\tx"))
    }

    // ---------------------------------------------------------------- 缓冲的上限

    @Test
    fun `收满上限还没有结论 - 放弃`() {
        val prefix = "GET / HTTP/1.1\r\nCookie: "
        val filler = "x".repeat(HttpHostSniffer.DEFAULT_MAX_BYTES)
        assertSame(Sniffed.TooLong, sniff(prefix + filler + "\r\nHost: example.com\r\n\r\n"))
        // 请求行自己就超过上限。
        assertSame(Sniffed.TooLong, sniff("GET /" + filler))
        // 一段一段来: 没满之前是还要更多，满了的那一刻放弃。
        val sniffer = HttpHostSniffer(maxBytes = 64)
        val request = ascii(prefix + "y".repeat(100))
        assertSame(Sniffed.NeedMore, sniffer.feed(request, 0, 63))
        assertSame(Sniffed.TooLong, sniffer.feed(request, 63, 1))
        assertSame(Sniffed.TooLong, sniffer.feed(request, 64, 30))
    }

    @Test
    fun `Host 那一行正好在上限以内时取得到，差一个字节就取不到`() {
        val request = "GET / HTTP/1.1\r\nHost: example.com\r\n"
        assertEquals(found("example.com"), sniff(request + "X: 1\r\n\r\n", maxBytes = request.length))
        assertSame(Sniffed.TooLong, sniff(request + "X: 1\r\n\r\n", maxBytes = request.length - 1))
        // 上限比默认的初始缓冲还小、上限是 0 的也不出错。
        assertSame(Sniffed.TooLong, sniff(request, maxBytes = 5))
        assertSame(Sniffed.TooLong, sniff(request, maxBytes = 0))
        // 头很多、要扩几次缓冲的。
        val many = "GET / HTTP/1.1\r\n" + (1..300).joinToString("") { "X-Header-$it: value\r\n" } + "Host: example.com\r\n\r\n"
        assertEquals(found("example.com"), sniff(many))
    }

    @Test
    fun `有了结论以后不再看；空的一段、范围不对的一段当作没喂`() {
        val request = ascii("GET / HTTP/1.1\r\nHost: example.com\r\n\r\n")
        val sniffer = HttpHostSniffer()
        assertSame(Sniffed.NeedMore, sniffer.feed(request, 0, 0))
        assertSame(Sniffed.NeedMore, sniffer.feed(request, -1, 4))
        assertSame(Sniffed.NeedMore, sniffer.feed(request, 0, request.size + 1))
        assertEquals(found("example.com"), sniffer.feed(request, 0, request.size))
        val other = ascii("GET / HTTP/1.1\r\nHost: other.example.net\r\n\r\n")
        assertEquals(found("example.com"), sniffer.feed(other, 0, other.size))
        assertEquals(found("example.com"), sniffer.result)
    }

    // ---------------------------------------------------------------- 性质

    private class Request(val host: String, val bytes: ByteArray)

    /** 任意的合法请求: 方法、目标、Host 前后别的头、行尾的写法都是随机的。 */
    private val request: Arb<Request> = arbitrary {
        val host = NetSamples.hostname.bind()
        val eol = Arb.element("\r\n", "\n").bind()
        val header = arbitrary { "X-${Arb.element("A", "Trace", "Accept", "Cookie").bind()}: ${"v".repeat(Arb.int(0..30).bind())}" }
        val before = Arb.list(header, 0..4).bind()
        val after = Arb.list(header, 0..3).bind()
        val hostLine = Arb.element("Host", "host", "HOST", "hOst").bind() + ":" + " ".repeat(Arb.int(0..2).bind()) +
            (if (Arb.boolean().bind()) host.uppercase() else host) + (if (Arb.boolean().bind()) ":${Arb.int(0..65535).bind()}" else "")
        val lines = listOf("${Arb.element("GET", "POST", "HEAD", "DELETE").bind()} /${"p".repeat(Arb.int(0..20).bind())} HTTP/1.${Arb.int(0..1).bind()}") +
            before + hostLine + after + ""
        Request(host, ascii(lines.joinToString(eol) + eol + "body"))
    }

    @Test
    fun `任意字节输入都不抛异常`() {
        PropTest.forAll(NetSamples.bytes(0..300), Arb.int(-3..310), Arb.int(-3..310)) { bytes, offset, length ->
            HttpHostSniffer().feed(bytes, 0, bytes.size)
            HttpHostSniffer().feed(bytes, offset, length)
            HttpHostSniffer(maxBytes = 40).feed(bytes, 0, bytes.size)
            // 开头换成合法的请求行，让解析走到头那一段。
            val shaped = ascii("GET / HTTP/1.1\r\nhost:") + bytes
            HttpHostSniffer().feed(shaped, 0, shaped.size)
            HostSniffer().feed(bytes, offset, length)
            HostSniffer().feed(shaped, 0, shaped.size)
        }
    }

    @Test
    fun `合法的请求能取回生成时放进去的域名，怎么分段都一样`() {
        PropTest.forAll(request, NetSamples.cuts) { request, cuts ->
            assertEquals(found(request.host), HttpHostSniffer().feed(request.bytes, 0, request.bytes.size))
            assertEquals(found(request.host), sniffInPieces(HttpHostSniffer(), request.bytes, cuts))
            assertEquals(found(request.host), sniffInPieces(HostSniffer(), request.bytes, cuts))
        }
    }

    @Test
    fun `改坏的请求和任意字节 - 怎么分段结果都一样，上限很小的时候也一样`() {
        PropTest.forAll(request, NetSamples.cuts, NetSamples.damage) { request, cuts, damage ->
            val damaged = NetSamples.damaged(request.bytes, damage)
            val whole = HttpHostSniffer().feed(damaged, 0, damaged.size)
            assertEquals(whole, sniffInPieces(HttpHostSniffer(), damaged, cuts))
            if (whole is Sniffed.Found) assertEquals(whole.host, Hostnames.normalize(whole.host))
            assertEquals(HttpHostSniffer(48).feed(damaged, 0, damaged.size), sniffInPieces(HttpHostSniffer(48), damaged, cuts))
            assertEquals(HostSniffer().feed(damaged, 0, damaged.size), sniffInPieces(HostSniffer(), damaged, cuts))
        }
        PropTest.forAll(NetSamples.bytes(0..200), NetSamples.cuts) { bytes, cuts ->
            val shaped = ascii("GET / HTTP/1.1\r\n") + bytes
            assertEquals(HttpHostSniffer().feed(bytes, 0, bytes.size), sniffInPieces(HttpHostSniffer(), bytes, cuts))
            assertEquals(HttpHostSniffer().feed(shaped, 0, shaped.size), sniffInPieces(HttpHostSniffer(), shaped, cuts))
            assertEquals(HostSniffer().feed(shaped, 0, shaped.size), sniffInPieces(HostSniffer(), shaped, cuts))
        }
    }

    // ---------------------------------------------------------------- 两种协议一起试

    @Test
    fun `流开头的嗅探器 - TLS 的给 SNI，HTTP 的给 Host，都不是就说不是`() {
        val tls = TlsSamples.simple("secure.example.com")
        assertEquals(Sniffed.Found("secure.example.com", HostSource.SNI), HostSniffer().feed(tls, 0, tls.size))

        val http = ascii("GET / HTTP/1.1\r\nHost: plain.example.com\r\n\r\n")
        assertEquals(Sniffed.Found("plain.example.com", HostSource.HTTP_HOST), HostSniffer().feed(http, 0, http.size))

        val other = hex("53 53 48 2d 32 2e 30")
        assertSame(Sniffed.NotMatched, HostSniffer().feed(other, 0, other.size))
        assertSame(Sniffed.NotMatched, HostSniffer().feed(ByteArray(1), 0, 1))
    }

    @Test
    fun `流开头的嗅探器 - 没有域名和太长的结论照样传出来；有了结论以后不再看`() {
        val noSni = TlsSamples.records(TlsSamples.clientHello(extensions = null))
        assertSame(Sniffed.NoHost, HostSniffer().feed(noSni, 0, noSni.size))
        val noHost = ascii("GET / HTTP/1.0\r\n\r\n")
        assertSame(Sniffed.NoHost, HostSniffer().feed(noHost, 0, noHost.size))
        val long = ascii("GET /" + "x".repeat(HttpHostSniffer.DEFAULT_MAX_BYTES))
        assertSame(Sniffed.TooLong, HostSniffer().feed(long, 0, long.size))

        val sniffer = HostSniffer()
        assertSame(Sniffed.NeedMore, sniffer.result)
        assertSame(Sniffed.NeedMore, sniffer.feed(ByteArray(0), 0, 0))
        val http = ascii("GET / HTTP/1.1\r\nHost: example.com\r\n\r\n")
        assertSame(Sniffed.NeedMore, sniffer.feed(http, 0, 10))
        assertEquals(Sniffed.Found("example.com", HostSource.HTTP_HOST), sniffer.feed(http, 10, http.size - 10))
        val tls = TlsSamples.simple("other.example.net")
        assertEquals(Sniffed.Found("example.com", HostSource.HTTP_HOST), sniffer.feed(tls, 0, tls.size))
        assertEquals(Sniffed.Found("example.com", HostSource.HTTP_HOST), sniffer.result)
    }
}
