package io.github.handsomevictor.accessmonitor.core.net

import io.github.handsomevictor.accessmonitor.core.net.NetSamples.Writer
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.ascii
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.hex
import io.github.handsomevictor.accessmonitor.core.net.TlsSamples.clientHello
import io.github.handsomevictor.accessmonitor.core.net.TlsSamples.extension
import io.github.handsomevictor.accessmonitor.core.net.TlsSamples.records
import io.github.handsomevictor.accessmonitor.core.net.TlsSamples.serverNames
import io.github.handsomevictor.accessmonitor.core.net.TlsSamples.sni
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** 从 TLS ClientHello 里取 SNI（PT-15、PT-16）。 */
class TlsSniSnifferTest {

    private fun sniff(stream: ByteArray, maxHelloBytes: Int = TlsSniSniffer.DEFAULT_MAX_HELLO_BYTES): Sniffed =
        TlsSniSniffer(maxHelloBytes).feed(stream, 0, stream.size)

    private fun found(host: String): Sniffed = Sniffed.Found(host, HostSource.SNI)

    /** 整条 ClientHello 装在一条记录里，内容是 [body]（握手头之后的部分）。 */
    private fun helloWithBody(body: ByteArray): ByteArray = records(TlsSamples.handshake(1, body))

    /** 版本和随机数之后的部分自己写，用来造格式坏了的 ClientHello。 */
    private fun body(afterRandom: String): ByteArray = hex("0303") + ByteArray(32) + hex(afterRandom)

    // ---------------------------------------------------------------- 手工排的样本

    /**
     * 最小的带 SNI 的 ClientHello（TLS 1.2 的写法），主机名是 example.com。按 RFC 5246 第 7.4.1.2 节、
     * RFC 6066 第 3 节手工排的:
     * 记录头（握手、版本 3.1、长 67），握手头（ClientHello、长 63），版本 3.3，32 字节随机数（这里是 00 到 1f），
     * 空的会话标识，一个密码套件，一个压缩方法，扩展共 20 字节: 类型 0、长 16、列表长 14、主机名类型 0、长 11、名字。
     */
    private val minimalHello = hex(
        """
        16 03 01 00 43
        01 00 00 3f
        03 03
        00 01 02 03 04 05 06 07 08 09 0a 0b 0c 0d 0e 0f 10 11 12 13 14 15 16 17 18 19 1a 1b 1c 1d 1e 1f
        00
        00 02 13 01
        01 00
        00 14
        00 00  00 10  00 0e  00  00 0b  65 78 61 6d 70 6c 65 2e 63 6f 6d
        """,
    )

    /**
     * TLS 1.3 的写法: SNI 不在第一个。前面有 supported_versions（43）、supported_groups（10）、
     * 一个很长的 key_share（51，这里是编的 1200 个字节，和带抗量子密钥交换时差不多长），后面还有别的扩展。
     */
    private val modernHello: ByteArray = records(
        clientHello(
            extensions = listOf(
                extension(43, hex("02 0304")),
                extension(10, hex("0004 001d 0017")),
                extension(51, Writer().u16(1204).u16(0x11ec).u16(1200).put(ByteArray(1200) { (it * 7).toByte() }).bytes()),
                sni("www.example.org"),
                extension(13, hex("0004 0403 0804")),
                extension(0xfe0d, ByteArray(64) { 0x5a }),
            ),
            sessionId = ByteArray(32) { 0x11 },
        ),
    )

    @Test
    fun `最小的 ClientHello - 取到主机名`() {
        assertEquals(found("example.com"), sniff(minimalHello))
    }

    @Test
    fun `SNI 不在第一个扩展 - 一个个跳过去找到`() {
        assertEquals(found("www.example.org"), sniff(modernHello))
    }

    @Test
    fun `一个字节一个字节地到 - 到齐之前一直说还要更多`() {
        val sniffer = TlsSniSniffer()
        for (i in 0 until minimalHello.size - 1) {
            assertSame(Sniffed.NeedMore, sniffer.feed(minimalHello, i, 1), "第 $i 个字节")
            assertSame(Sniffed.NeedMore, sniffer.result)
        }
        assertEquals(found("example.com"), sniffer.feed(minimalHello, minimalHello.size - 1, 1))
        assertEquals(found("example.com"), sniffer.result)
    }

    @Test
    fun `一个 ClientHello 拆在几条记录里 - 接起来再解析`() {
        val handshake = clientHello(listOf(extension(43, hex("02 0304")), sni("example.com")))
        for (sizes in listOf(listOf(1), listOf(3), listOf(4, 1), listOf(5, 60, 2), listOf(handshake.size - 1))) {
            assertEquals(found("example.com"), sniff(records(handshake, sizes)), "每条记录 $sizes 字节")
        }
        // 记录头里版本号的后一个字节可以是 0 到 4。
        for (minor in 0..4) assertEquals(found("example.com"), sniff(records(handshake, minor = minor)))
    }

    @Test
    fun `有了结论以后不再看 - 后面喂什么都一样；ClientHello 后面的字节不影响`() {
        val sniffer = TlsSniSniffer()
        val stream = minimalHello + hex("17 03 03 00 05 01 02 03 04 05") + ByteArray(50) { 0x77 }
        assertEquals(found("example.com"), sniffer.feed(stream, 0, stream.size))
        assertEquals(found("example.com"), sniffer.feed(ByteArray(10), 0, 10))

        val not = TlsSniSniffer()
        assertSame(Sniffed.NotMatched, not.feed(hex("47 45 54"), 0, 3))
        assertSame(Sniffed.NotMatched, not.feed(minimalHello, 0, minimalHello.size))
    }

    @Test
    fun `空的一段、范围不在数组里的一段 - 当作没喂`() {
        val sniffer = TlsSniSniffer()
        assertSame(Sniffed.NeedMore, sniffer.feed(minimalHello, 0, 0))
        assertSame(Sniffed.NeedMore, sniffer.feed(minimalHello, -1, 5))
        assertSame(Sniffed.NeedMore, sniffer.feed(minimalHello, 0, minimalHello.size + 1))
        assertSame(Sniffed.NeedMore, sniffer.feed(minimalHello, 3, -1))
        assertEquals(found("example.com"), sniffer.feed(minimalHello, 0, minimalHello.size))
    }

    // ---------------------------------------------------------------- 没有主机名

    @Test
    fun `没有扩展、有扩展但没有 SNI - 是 ClientHello 但没有主机名`() {
        assertSame(Sniffed.NoHost, sniff(records(clientHello(extensions = null))))
        assertSame(Sniffed.NoHost, sniff(records(clientHello(extensions = emptyList()))))
        assertSame(Sniffed.NoHost, sniff(records(clientHello(listOf(extension(43, hex("02 0304")), extension(10, hex("0002 001d")))))))
    }

    @Test
    fun `SNI 的列表里 - 取主机名类型的第一项；没有这种类型就是没有`() {
        fun withNames(vararg entries: Pair<Int, ByteArray>): Sniffed =
            sniff(records(clientHello(listOf(extension(0, serverNames(*entries))))))
        assertEquals(found("first.example.com"), withNames(0 to ascii("first.example.com"), 0 to ascii("second.example.com")))
        assertEquals(found("example.net"), withNames(7 to ascii("ignored"), 0 to ascii("example.net")))
        assertSame(Sniffed.NoHost, withNames(7 to ascii("example.com")))
        assertSame(Sniffed.NoHost, withNames())
    }

    @Test
    fun `主机名不合规矩的当作没有 - 空的、太长、非 ASCII、IP 地址、有空格`() {
        fun withHost(name: ByteArray): Sniffed = sniff(records(clientHello(listOf(extension(0, serverNames(0 to name))))))
        assertSame(Sniffed.NoHost, withHost(ByteArray(0)))
        assertSame(Sniffed.NoHost, withHost(ascii("a".repeat(63) + "." + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(62))))
        assertSame(Sniffed.NoHost, withHost(ascii("a".repeat(64) + ".example.com")))
        assertSame(Sniffed.NoHost, withHost("例子.example.com".toByteArray(Charsets.UTF_8)))
        assertSame(Sniffed.NoHost, withHost(byteArrayOf(0x65, 0x00, 0x2e, 0x63, 0x6f, 0x6d)))
        assertSame(Sniffed.NoHost, withHost(ascii("192.0.2.1")))
        assertSame(Sniffed.NoHost, withHost(ascii("exam ple.com")))
        assertSame(Sniffed.NoHost, withHost(ascii("example..com")))
        // 最长的合规矩的名字（253 个字符）和大写的名字。
        val longest = "a".repeat(63) + "." + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(61)
        assertEquals(found(longest), withHost(ascii(longest)))
        assertEquals(found("xn--fsq.example.com"), withHost(ascii("XN--FSQ.Example.COM")))
    }

    // ---------------------------------------------------------------- 不是 TLS

    @Test
    fun `记录头不对 - 第一个不对的字节一到就说不是`() {
        fun firstVerdict(stream: ByteArray): Pair<Int, Sniffed> {
            val sniffer = TlsSniSniffer()
            for (i in stream.indices) {
                val verdict = sniffer.feed(stream, i, 1)
                if (verdict !== Sniffed.NeedMore) return i to verdict
            }
            return stream.size to sniffer.result
        }
        // 类型不是握手（22）: 明文 HTTP、应用数据、警告。
        for (first in listOf(0x47, 0x17, 0x15, 0x00, 0x80, 0xff)) {
            assertEquals(0 to Sniffed.NotMatched, firstVerdict(minimalHello.copyOf().also { it[0] = first.toByte() }))
        }
        // 主版本号不是 3；次版本号大于 4。
        assertEquals(1 to Sniffed.NotMatched, firstVerdict(minimalHello.copyOf().also { it[1] = 2 }))
        assertEquals(2 to Sniffed.NotMatched, firstVerdict(minimalHello.copyOf().also { it[2] = 5 }))
        // 记录的长度是 0；超过 16384。
        assertEquals(4 to Sniffed.NotMatched, firstVerdict(hex("16 03 01 00 00")))
        assertEquals(4 to Sniffed.NotMatched, firstVerdict(hex("16 03 01 40 01")))
        // 握手的类型不是 ClientHello（这里是 ServerHello）。
        assertEquals(5 to Sniffed.NotMatched, firstVerdict(minimalHello.copyOf().also { it[5] = 2 }))
        // ClientHello 说自己只有 40 个字节，比最短的还短。
        assertEquals(8 to Sniffed.NotMatched, firstVerdict(hex("16 03 01 00 2c  01 00 00 28") + ByteArray(40)))
    }

    @Test
    fun `ClientHello 没收完，中间来了别的类型的记录 - 不是`() {
        val handshake = clientHello(listOf(sni("example.com")))
        val first = records(handshake.copyOf(20))
        assertSame(Sniffed.NotMatched, sniff(first + hex("14 03 03 00 01 01")))
        assertSame(Sniffed.NeedMore, sniff(first))
    }

    @Test
    fun `ClientHello 的格式坏了 - 不是`() {
        val cases = mapOf(
            "会话标识超过 32 字节" to body("21" + "00".repeat(33) + "0002 1301 0100"),
            "会话标识伸到外面" to body("20" + "00".repeat(8)),
            "密码套件的长度是奇数" to body("00 0003 130113 0100"),
            "密码套件是空的" to body("00 0000 0100 0000 0000"),
            "密码套件伸到外面" to body("00 00ff 1301 0100 0000"),
            "没有压缩方法" to body("00 0002 1301 00 0000 0000"),
            "压缩方法伸到外面" to body("00 0002 1301 09 0000 0000"),
            "扩展的总长度只有一个字节" to body("00 0002 1301 0100 00"),
            "扩展的总长度伸到外面" to body("00 0002 1301 0100 0064 0000"),
            "一个扩展的头不够 4 个字节" to body("00 0002 1301 0100 0003 000000"),
            "一个扩展的长度伸到外面" to body("00 0002 1301 0100 0006 002b 0009 0000"),
            "SNI 扩展是空的" to body("00 0002 1301 0100 0004 0000 0000"),
            "SNI 的列表伸到外面" to body("00 0002 1301 0100 0006 0000 0002 0009"),
            "SNI 的一项不够 3 个字节" to body("00 0002 1301 0100 0008 0000 0004 0002 0000"),
            "SNI 的名字伸到外面" to body("00 0002 1301 0100 000a 0000 0006 0004 00 0009 61"),
        )
        for ((what, bytes) in cases) assertSame(Sniffed.NotMatched, sniff(helloWithBody(bytes)), what)
    }

    @Test
    fun `扩展的后面还有多余的字节 - 不影响`() {
        val good = body("00 0002 1301 0100 0014 0000 0010 000e 00 000b") + ascii("example.com")
        assertEquals(found("example.com"), sniff(helloWithBody(good)))
        assertEquals(found("example.com"), sniff(helloWithBody(good + hex("aabbcc"))))
    }

    // ---------------------------------------------------------------- 缓冲的上限

    @Test
    fun `ClientHello 超过上限 - 一看到长度就放弃`() {
        val handshake = clientHello(listOf(extension(21, ByteArray(300)), sni("example.com")))
        val stream = records(handshake)
        assertEquals(found("example.com"), sniff(stream, maxHelloBytes = handshake.size - 4))
        assertSame(Sniffed.TooLong, sniff(stream, maxHelloBytes = handshake.size - 5))
        // 只喂到握手头（记录头 5 个字节加握手头 4 个字节）就已经有结论，不用等后面的。
        val sniffer = TlsSniSniffer(maxHelloBytes = 100)
        assertSame(Sniffed.NeedMore, sniffer.feed(stream, 0, 8))
        assertSame(Sniffed.TooLong, sniffer.feed(stream, 8, 1))

        // 默认的上限是 16384: 正好这么长的可以，多一个字节不行。
        // 这两个样本的第一条记录都正好是 16384 字节（一条记录最多这么长），剩下的在第二条里。
        fun sized(bodyLength: Int): ByteArray {
            val fixed = clientHello(listOf(extension(21, ByteArray(0)), sni("example.com"))).size - 4
            return records(clientHello(listOf(extension(21, ByteArray(bodyLength - fixed)), sni("example.com"))), listOf(16384))
        }
        assertEquals(found("example.com"), sniff(sized(TlsSniSniffer.DEFAULT_MAX_HELLO_BYTES)))
        assertSame(Sniffed.TooLong, sniff(sized(TlsSniSniffer.DEFAULT_MAX_HELLO_BYTES + 1)))
    }

    // ---------------------------------------------------------------- PT-15、PT-16

    /** 把一串字节按 [cuts] 切开，一段一段喂。 */
    private fun sniffInPieces(sniffer: StreamSniffer, stream: ByteArray, cuts: List<Int>): Sniffed {
        var last: Sniffed = Sniffed.NeedMore
        for (piece in NetSamples.split(stream, cuts)) {
            // 每一段放在一个更大的数组中间，顺便确认偏移用对了。
            val padded = ByteArray(3) { 0x16 } + piece + ByteArray(2) { 0x16 }
            last = sniffer.feed(padded, 3, piece.size)
            assertSame(last, sniffer.result)
        }
        return last
    }

    @Test
    fun `PT-15 任意字节输入都不抛异常`() {
        PropTest.forAll(NetSamples.bytes(0..300), Arb.int(-3..310), Arb.int(-3..310)) { bytes, offset, length ->
            TlsSniSniffer().feed(bytes, 0, bytes.size)
            TlsSniSniffer().feed(bytes, offset, length)
            // 开头换成握手记录的头，让解析走得更深。
            val shaped = hex("16 03 01") + bytes
            TlsSniSniffer().feed(shaped, 0, shaped.size)
            // 再深一层: 记录头和握手头都是对的（ClientHello 长 60 和长 252 两种），后面的内容是随机的。
            for (prefix in listOf("16 03 03 00 40  01 00 00 3c  03 03", "16 03 03 01 00  01 00 00 fc  03 03")) {
                val deeper = hex(prefix) + bytes
                TlsSniSniffer().feed(deeper, 0, deeper.size)
            }
        }
    }

    @Test
    fun `PT-15 合法的 ClientHello 能取回生成时放进去的域名`() {
        PropTest.forAll(TlsSamples.hello) { hello ->
            assertEquals(found(hello.host.lowercase()), sniff(hello.stream))
        }
    }

    @Test
    fun `PT-15 把合法的 ClientHello 改坏 - 不抛异常；还说找到了的话，名字一定合规矩`() {
        PropTest.forAll(TlsSamples.hello, NetSamples.damage) { hello, damage ->
            val verdict = sniff(NetSamples.damaged(hello.stream, damage))
            if (verdict is Sniffed.Found) {
                assertEquals(HostSource.SNI, verdict.source)
                assertEquals(verdict.host, Hostnames.normalize(verdict.host))
            }
        }
    }

    @Test
    fun `PT-16 ClientHello 被拆成任意多段到达时，结果和整段到达一样`() {
        PropTest.forAll(TlsSamples.hello, NetSamples.cuts) { hello, cuts ->
            val stream = hello.stream
            assertEquals(found(hello.host.lowercase()), sniffInPieces(TlsSniSniffer(), stream, cuts))
        }
    }

    @Test
    fun `PT-16 改坏的 ClientHello 和任意字节 - 怎么分段结果都一样`() {
        PropTest.forAll(TlsSamples.hello, NetSamples.cuts, NetSamples.damage) { hello, cuts, damage ->
            val damaged = NetSamples.damaged(hello.stream, damage)
            assertEquals(sniff(damaged), sniffInPieces(TlsSniSniffer(), damaged, cuts))
            // 上限很小的时候也一样。
            assertEquals(sniff(damaged, maxHelloBytes = 120), sniffInPieces(TlsSniSniffer(120), damaged, cuts))
        }
        PropTest.forAll(NetSamples.bytes(0..200), NetSamples.cuts) { bytes, cuts ->
            val shaped = hex("16 03 01") + bytes
            assertEquals(sniff(bytes), sniffInPieces(TlsSniSniffer(), bytes, cuts))
            assertEquals(sniff(shaped), sniffInPieces(TlsSniSniffer(), shaped, cuts))
        }
    }
}
