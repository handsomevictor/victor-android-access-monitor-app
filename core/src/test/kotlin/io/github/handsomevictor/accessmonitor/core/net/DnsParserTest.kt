package io.github.handsomevictor.accessmonitor.core.net

import io.github.handsomevictor.accessmonitor.core.net.NetSamples.Writer
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.ascii
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.hex
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.ip
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration

/** DNS 报文的解析（PT-14）。 */
class DnsParserTest {

    // ---------------------------------------------------------------- 造样本用的（只在测试里）

    private companion object {
        /** [pointingInto] 里藏起来的那段字节在报文里的偏移: 头 12，问题 19，TXT 记录的名字和固定部分 12。 */
        const val HIDDEN_AT = 43
    }

    /** 不压缩的名字: 每个标签前面一个字节的长度，最后一个 0。 */
    private fun name(text: String): ByteArray {
        val out = Writer()
        if (text != ".") {
            for (label in text.split('.')) out.u8(label.length).put(ascii(label))
        }
        return out.u8(0).bytes()
    }

    private fun question(name: String, type: Int = DnsType.A): ByteArray = Writer().put(name(name)).u16(type).u16(1).bytes()

    private fun record(owner: ByteArray, type: Int, data: ByteArray, ttl: Long = 60, recordClass: Int = 1): ByteArray =
        Writer().put(owner).u16(type).u16(recordClass).u32(ttl).u16(data.size).put(data).bytes()

    private fun a(owner: String, address: String, ttl: Long = 60): ByteArray = record(name(owner), DnsType.A, ip(address).toByteArray(), ttl)

    private fun aaaa(owner: String, address: String): ByteArray = record(name(owner), DnsType.AAAA, ip(address).toByteArray())

    private fun cname(owner: String, target: String, ttl: Long = 300): ByteArray = record(name(owner), DnsType.CNAME, name(target), ttl)

    private fun message(
        questions: List<ByteArray>,
        answers: List<ByteArray> = emptyList(),
        flags: Int = 0x8180,
        id: Int = 0x1234,
        questionCount: Int = questions.size,
        answerCount: Int = answers.size,
    ): ByteArray {
        val out = Writer().u16(id).u16(flags).u16(questionCount).u16(answerCount).u16(0).u16(0)
        questions.forEach { out.put(it) }
        answers.forEach { out.put(it) }
        return out.bytes()
    }

    // ---------------------------------------------------------------- 手工排的样本

    /** 查 example.com 的 A 记录。按 RFC 1035 第 4 节手工排的。 */
    private val query = hex(
        """
        12 34  01 00  00 01  00 00  00 00  00 00
        07 65 78 61 6d 70 6c 65  03 63 6f 6d  00   00 01  00 01
        """,
    )

    /**
     * 查 www.example.com 的应答，带压缩指针。按 RFC 1035 第 4.1.4 节手工排的:
     * - 问题在偏移 12。
     * - 第 1 条: `c0 0c`（指向偏移 12 的 www.example.com）CNAME cdn.example.org，数据从偏移 45 开始。
     * - 第 2 条: `c0 2d`（指向偏移 45 的 cdn.example.org）A 192.0.2.1。
     * - 第 3 条: `c0 2d` AAAA 2001:db8::1。
     */
    private val compressedResponse = hex(
        """
        12 34  81 80  00 01  00 03  00 00  00 00
        03 77 77 77  07 65 78 61 6d 70 6c 65  03 63 6f 6d  00   00 01  00 01
        c0 0c  00 05  00 01  00 00 01 2c  00 11
              03 63 64 6e  07 65 78 61 6d 70 6c 65  03 6f 72 67  00
        c0 2d  00 01  00 01  00 00 00 3c  00 04   c0 00 02 01
        c0 2d  00 1c  00 01  00 00 00 3c  00 10   20 01 0d b8 00 00 00 00 00 00 00 00 00 00 00 01
        """,
    )

    /**
     * 同一个问题，别名自己也用了指针: 数据是 `04 edge c0 10`（edge 接上偏移 16 的 example.com）。
     * 第 2 条的名字指向这段数据（偏移 45），要连跳两次。
     */
    private val pointerInsideAlias = hex(
        """
        ab cd  81 80  00 01  00 02  00 00  00 00
        03 77 77 77  07 65 78 61 6d 70 6c 65  03 63 6f 6d  00   00 01  00 01
        c0 0c  00 05  00 01  00 00 01 2c  00 07   04 65 64 67 65  c0 10
        c0 2d  00 01  00 01  00 00 00 3c  00 04   c6 33 64 07
        """,
    )

    @Test
    fun `查询 - 读出问题`() {
        val message = DnsParser.parse(query)!!
        assertEquals(0x1234, message.id)
        assertFalse(message.isResponse)
        assertFalse(message.truncated)
        assertEquals(0, message.responseCode)
        assertEquals(listOf(DnsQuestion("example.com", DnsType.A)), message.questions)
        assertTrue(message.answers.isEmpty())
        // 查询不说明任何地址。
        assertTrue(message.resolutions().isEmpty())
    }

    @Test
    fun `带压缩指针的应答 - 名字都读对，地址记在最初查询的名字上`() {
        val message = DnsParser.parse(compressedResponse)!!
        assertTrue(message.isResponse)
        assertEquals(listOf(DnsQuestion("www.example.com", DnsType.A)), message.questions)
        assertEquals(
            listOf(
                DnsAliasRecord("www.example.com", 300, "cdn.example.org"),
                DnsAddressRecord("cdn.example.org", 60, ip("192.0.2.1")),
                DnsAddressRecord("cdn.example.org", 60, ip("2001:db8::1")),
            ),
            message.answers,
        )
        assertEquals(
            listOf(
                DnsResolution("www.example.com", ip("192.0.2.1"), 60),
                DnsResolution("www.example.com", ip("2001:db8::1"), 60),
            ),
            message.resolutions(),
        )
    }

    @Test
    fun `别名里也有指针 - 连跳两次也读得对`() {
        val message = DnsParser.parse(pointerInsideAlias)!!
        assertEquals(
            listOf(
                DnsAliasRecord("www.example.com", 300, "edge.example.com"),
                DnsAddressRecord("edge.example.com", 60, ip("198.51.100.7")),
            ),
            message.answers,
        )
        assertEquals(listOf(DnsResolution("www.example.com", ip("198.51.100.7"), 60)), message.resolutions())
    }

    @Test
    fun `报文不在数组开头时，指针的偏移从报文的开头算`() {
        val padded = ByteArray(7) { 0x55 } + compressedResponse + ByteArray(5) { 0x66 }
        assertEquals(DnsParser.parse(compressedResponse), DnsParser.parse(padded, 7, compressedResponse.size))
        assertNull(DnsParser.parse(padded, 7, compressedResponse.size + 6))
        assertNull(DnsParser.parse(padded, -1, 20))
    }

    // ---------------------------------------------------------------- 应答的内容

    @Test
    fun `一长串别名 - 一路跟到最初查询的名字`() {
        val message = DnsParser.parse(
            message(
                listOf(question("a.example.com")),
                listOf(
                    cname("a.example.com", "b.example.net"),
                    cname("b.example.net", "c.example.org"),
                    a("c.example.org", "192.0.2.7", ttl = 30),
                    a("c.example.org", "192.0.2.8", ttl = 30),
                ),
            ),
        )!!
        assertEquals(
            listOf(DnsResolution("a.example.com", ip("192.0.2.7"), 30), DnsResolution("a.example.com", ip("192.0.2.8"), 30)),
            message.resolutions(),
        )
    }

    @Test
    fun `和查询的名字接不上的记录不算`() {
        val message = DnsParser.parse(
            message(
                listOf(question("a.example.com")),
                listOf(
                    a("a.example.com", "192.0.2.1"),
                    a("other.example.org", "192.0.2.99"),
                    cname("unrelated.example.net", "a.example.com"),
                ),
            ),
        )!!
        assertEquals(3, message.answers.size)
        assertEquals(listOf(DnsResolution("a.example.com", ip("192.0.2.1"), 60)), message.resolutions())
    }

    @Test
    fun `别名成环、别名太长 - 停得下来`() {
        val loop = DnsParser.parse(
            message(
                listOf(question("a.example.com")),
                listOf(cname("a.example.com", "b.example.com"), cname("b.example.com", "a.example.com"), a("b.example.com", "192.0.2.1")),
            ),
        )!!
        assertEquals(listOf(DnsResolution("a.example.com", ip("192.0.2.1"), 60)), loop.resolutions())

        // 20 步的别名: 只走 16 步，第 17 个名字上的地址还算，更远的不算。
        val names = (0..20).map { "n$it.example.com" }
        val chain = (0 until 20).map { cname(names[it], names[it + 1]) }
        val long = DnsParser.parse(
            message(listOf(question(names[0])), chain + a(names[16], "192.0.2.16") + a(names[17], "192.0.2.17") + a(names[20], "192.0.2.20")),
        )!!
        assertEquals(listOf(DnsResolution(names[0], ip("192.0.2.16"), 60)), long.resolutions())
    }

    @Test
    fun `同一个名字有两条别名时只认第一条；同一个地址出现两次只记一次`() {
        val message = DnsParser.parse(
            message(
                listOf(question("a.example.com")),
                listOf(
                    cname("a.example.com", "b.example.com"),
                    cname("a.example.com", "c.example.com"),
                    a("b.example.com", "192.0.2.1"),
                    a("b.example.com", "192.0.2.1"),
                    a("c.example.com", "192.0.2.2"),
                ),
            ),
        )!!
        assertEquals(listOf(DnsResolution("a.example.com", ip("192.0.2.1"), 60)), message.resolutions())
    }

    @Test
    fun `名字不分大小写，读出来都是小写`() {
        val message = DnsParser.parse(
            message(listOf(question("WwW.ExAmPlE.CoM")), listOf(a("www.EXAMPLE.com", "192.0.2.1"))),
        )!!
        assertEquals("www.example.com", message.questions.single().name)
        assertEquals(listOf(DnsResolution("www.example.com", ip("192.0.2.1"), 60)), message.resolutions())
    }

    @Test
    fun `标签里不是可见字符的字节、点和反斜杠写成转义`() {
        val odd = Writer().u8(5).put(byteArrayOf(0x61, 0x2e, 0x5c, 0x00, 0xe4.toByte())).u8(3).put(ascii("com")).u8(0).bytes()
        val message = DnsParser.parse(message(listOf(odd + hex("0001 0001"))))!!
        assertEquals("a\\046\\092\\000\\228.com", message.questions.single().name)
        // 下划线、连字符这些可见字符原样留着。
        assertEquals("_dns.x-y.example", DnsParser.parse(message(listOf(question("_dns.x-y.example"))))!!.questions.single().name)
    }

    @Test
    fun `根的名字是一个点；没有问题的应答不说明任何地址`() {
        val root = DnsParser.parse(message(listOf(question(".", type = 2))))!!
        assertEquals(listOf(DnsQuestion(".", 2)), root.questions)
        val noQuestion = DnsParser.parse(message(emptyList(), listOf(a("a.example.com", "192.0.2.1"))))!!
        assertEquals(1, noQuestion.answers.size)
        assertTrue(noQuestion.resolutions().isEmpty())
    }

    @Test
    fun `别的类型和别的类的记录跳过去，不影响后面的`() {
        val message = DnsParser.parse(
            message(
                listOf(question("a.example.com")),
                listOf(
                    record(name("a.example.com"), 16, ascii("\u0004text")),
                    record(name("a.example.com"), DnsType.A, hex("c0000263"), recordClass = 3),
                    a("a.example.com", "192.0.2.1"),
                ),
            ),
        )!!
        assertEquals(listOf(DnsAddressRecord("a.example.com", 60, ip("192.0.2.1"))), message.answers)
    }

    @Test
    fun `头里的标志 - 应答码、截短、存活时间的最大值`() {
        val nxdomain = DnsParser.parse(message(listOf(question("nope.example.com")), flags = 0x8183))!!
        assertEquals(3, nxdomain.responseCode)
        assertTrue(nxdomain.resolutions().isEmpty())
        assertTrue(DnsParser.parse(message(listOf(question("a.example.com")), flags = 0x8380))!!.truncated)
        val longLived = DnsParser.parse(message(listOf(question("a.example.com")), listOf(a("a.example.com", "192.0.2.1", ttl = 0xFFFF_FFFFL))))!!
        assertEquals(0xFFFF_FFFFL, longLived.answers.single().ttlSeconds)
    }

    // ---------------------------------------------------------------- 读不懂的

    @Test
    fun `不够 12 个字节、不是标准查询、个数太多 - 不认`() {
        assertNull(DnsParser.parse(ByteArray(0)))
        assertNull(DnsParser.parse(query.copyOf(11)))
        assertNotNull(DnsParser.parse(hex("0000 0000 0000 0000 0000 0000")))
        // 操作码 5（动态更新）。
        assertNull(DnsParser.parse(message(listOf(question("a.example.com")), flags = 0x2800)))
        val many = (1..9).map { question("q$it.example.com") }
        assertNotNull(DnsParser.parse(message(many.take(8))))
        assertNull(DnsParser.parse(message(many)))
        assertNull(DnsParser.parse(message(listOf(question("a.example.com")), answerCount = 257)))
    }

    @Test
    fun `个数对不上、记录伸到报文外面 - 不认`() {
        // 头里说有 2 个问题、1 条应答，实际没有那么多。
        assertNull(DnsParser.parse(message(listOf(question("a.example.com")), questionCount = 2)))
        assertNull(DnsParser.parse(message(listOf(question("a.example.com")), answerCount = 1)))
        val good = message(listOf(question("a.example.com")), listOf(a("a.example.com", "192.0.2.1")))
        assertNotNull(DnsParser.parse(good))
        // 从任何地方截断都读不懂（头里的个数对不上了）。
        for (size in DnsParser.HEADER_LENGTH until good.size) assertNull(DnsParser.parse(good, 0, size), "截到 $size")
        // 问题的类型和类不够 4 个字节；记录的固定部分不够 10 个字节。
        assertNull(DnsParser.parse(message(listOf(name("a.example.com") + hex("0001")))))
        assertNull(DnsParser.parse(message(listOf(question("a.example.com")), listOf(name("a.example.com") + hex("0001 0001 0000")))))
    }

    @Test
    fun `地址记录的长度不对、别名没有占满数据 - 不认`() {
        val q = listOf(question("a.example.com"))
        assertNull(DnsParser.parse(message(q, listOf(record(name("a.example.com"), DnsType.A, hex("c00002"))))))
        assertNull(DnsParser.parse(message(q, listOf(record(name("a.example.com"), DnsType.AAAA, hex("c0000201"))))))
        assertNull(DnsParser.parse(message(q, listOf(record(name("a.example.com"), DnsType.CNAME, name("b.example.com") + hex("00"))))))
        assertNull(DnsParser.parse(message(q, listOf(record(name("a.example.com"), DnsType.CNAME, hex("0362"))))))
    }

    @Test
    fun `名字 - 标签伸到报文外面、保留的标签类型、太长的名字 - 不认`() {
        assertNull(DnsParser.parse(message(listOf(hex("05 6162")))))
        assertNull(DnsParser.parse(message(listOf(hex("40 61 00 0001 0001")))))
        assertNull(DnsParser.parse(message(listOf(hex("80 61 00 0001 0001")))))
        // 没有结尾的 0。
        assertNull(DnsParser.parse(message(listOf(hex("01 61")))))
        // 4 个 63 字节的标签是 256 个字节，超过 255；最后一个标签是 61 个字节时正好 255。
        val label63 = Writer().u8(63).put(ByteArray(63) { 0x61 }).bytes()
        val label61 = Writer().u8(61).put(ByteArray(61) { 0x61 }).bytes()
        val tail = hex("00 0001 0001")
        assertNull(DnsParser.parse(message(listOf(label63 + label63 + label63 + label63 + tail))))
        val longest = DnsParser.parse(message(listOf(label63 + label63 + label63 + label61 + tail)))!!
        assertEquals(253, longest.questions.single().name.length)
    }

    @Test
    fun `压缩指针 - 指向自己、互相指、指向后面、指到报文外面、只有半个 - 不认`() {
        // 问题从偏移 12 开始。
        assertNull(DnsParser.parse(message(listOf(hex("c00c 0001 0001")))), "指向自己")
        assertNull(DnsParser.parse(message(listOf(hex("c00e c00c 0001 0001")))), "两个互相指")
        assertNull(DnsParser.parse(message(listOf(hex("c00f 00 0001 0001")))), "指向后面")
        assertNull(DnsParser.parse(message(listOf(hex("ffff 0001 0001")))), "指到报文外面")
        assertNull(DnsParser.parse(message(listOf(hex("c0")))), "只有半个指针")
        // 先读一个标签，再指回这个标签的开头: 绕回来了。
        assertNull(DnsParser.parse(message(listOf(hex("01 61 c00c 0001 0001")))), "读一段再绕回来")
        // 指向头里面（偏移 0 到 11）是允许往前指的，但那里的字节读不成名字。
        assertNull(DnsParser.parse(message(listOf(hex("c000 0001 0001")), id = 0x4000)), "指到头里的保留写法")
    }

    /**
     * 一个应答，里面藏着一段随便写的字节 [hidden]（放在一条 TXT 记录的数据里，解析时整段跳过），
     * 最后一条 A 记录的名字是一个指针，指到 [hidden] 的第 [entry] 个字节。
     * 这样可以让解析去读任意摆放的标签和指针。[hidden] 在报文里从偏移 [HIDDEN_AT] 开始。
     */
    private fun pointingInto(hidden: ByteArray, entry: Int): ByteArray {
        val question = question("a.example.com")
        val text = record(hex("c00c"), 16, hidden)
        check(DnsParser.HEADER_LENGTH + question.size + text.size - hidden.size == HIDDEN_AT)
        val address = record(Writer().u16(0xC000 or (HIDDEN_AT + entry)).bytes(), DnsType.A, ip("192.0.2.1").toByteArray())
        return message(listOf(question), listOf(text, address))
    }

    @Test
    fun `压缩指针 - 往前指的次数有上限`() {
        // 藏起来的是一串"一个标签加一个指针"，每个指针指向上一串；第一串指向问题里的名字（偏移 12）。
        // 读第 n 串要跳 n 次，再加上从记录的名字跳进来的那一次。
        fun chain(depth: Int): ByteArray {
            val out = Writer()
            for (i in 0 until depth) {
                val previous = if (i == 0) DnsParser.HEADER_LENGTH else HIDDEN_AT + 4 * (i - 1)
                out.u8(1).u8('b'.code).u16(0xC000 or previous)
            }
            return pointingInto(out.bytes(), 4 * (depth - 1))
        }
        val most = DnsParser.MAX_POINTER_HOPS - 1
        assertEquals("b.".repeat(most) + "a.example.com", DnsParser.parse(chain(most))!!.answers.single().name)
        assertNull(DnsParser.parse(chain(most + 1)))
    }

    // ---------------------------------------------------------------- TCP 上的拆帧

    @Test
    fun `TCP 上的报文 - 前两个字节是长度，收全了才给`() {
        val framed = Writer().u16(query.size).put(query).u16(compressedResponse.size).put(compressedResponse).bytes()
        assertEquals(DnsParser.NEED_MORE, DnsParser.tcpMessageLength(framed, 0, 0))
        assertEquals(DnsParser.NEED_MORE, DnsParser.tcpMessageLength(framed, 0, 1))
        assertEquals(DnsParser.NEED_MORE, DnsParser.tcpMessageLength(framed, 0, 2 + query.size - 1))
        assertEquals(query.size, DnsParser.tcpMessageLength(framed, 0, 2 + query.size))
        assertEquals(query.size, DnsParser.tcpMessageLength(framed, 0, framed.size))
        assertEquals(DnsParser.parse(query), DnsParser.parse(framed, 2, query.size))
        // 第二个报文紧跟在后面。
        val second = 2 + query.size
        val length = DnsParser.tcpMessageLength(framed, second, framed.size - second)
        assertEquals(compressedResponse.size, length)
        assertEquals(DnsParser.parse(compressedResponse), DnsParser.parse(framed, second + 2, length))
        // 长度是 0 的空报文；范围不对。
        assertEquals(0, DnsParser.tcpMessageLength(hex("0000"), 0, 2))
        assertEquals(DnsParser.NEED_MORE, DnsParser.tcpMessageLength(framed, framed.size, 2))
        assertEquals(DnsParser.NEED_MORE, DnsParser.tcpMessageLength(framed, -1, 4))
    }

    // ---------------------------------------------------------------- PT-14

    /** 一个合法的应答，问题和应答的个数、名字都是随机的。 */
    private val validResponse: Arb<ByteArray> = arbitrary {
        val names = Arb.list(NetSamples.hostname, 1..4).bind()
        val answers = Arb.list(
            arbitrary {
                val owner = Arb.element(names).bind()
                when (Arb.int(0..2).bind()) {
                    0 -> a(owner, "192.0.2.${Arb.int(1..254).bind()}")
                    1 -> aaaa(owner, "2001:db8::${Arb.int(1..9).bind()}")
                    else -> cname(owner, Arb.element(names).bind())
                }
            },
            0..6,
        ).bind()
        message(listOf(question(names[0])), answers)
    }

    @Test
    fun `PT-14 任意字节输入都不抛异常`() {
        assertTimeoutPreemptively(Duration.ofMinutes(5)) {
            PropTest.forAll(NetSamples.bytes(0..200), Arb.int(-3..210), Arb.int(-3..210)) { bytes, offset, length ->
                DnsParser.parse(bytes)?.resolutions()
                DnsParser.parse(bytes, offset, length)?.resolutions()
                DnsParser.tcpMessageLength(bytes, offset, length)
            }
            // 把合法的报文改坏: 比全随机的字节走得深。
            PropTest.forAll(validResponse, NetSamples.damage) { bytes, damage ->
                assertNotNull(DnsParser.parse(bytes))
                DnsParser.parse(NetSamples.damaged(bytes, damage))?.resolutions()
            }
        }
    }

    @Test
    fun `PT-14 压缩指针成环时能终止`() {
        assertTimeoutPreemptively(Duration.ofMinutes(5)) {
            // 头后面全是指针和短标签，指针的目标随机（指向自己、互相指、指回前面再读回来的都会有）。
            val soup: Arb<ByteArray> = arbitrary {
                val size = Arb.int(1..24).bind()
                val out = Writer().u16(0).u16(0x8180).u16(Arb.int(1..3).bind()).u16(Arb.int(0..3).bind()).u16(0).u16(0)
                for (i in 0 until size) {
                    when (Arb.int(0..3).bind()) {
                        0 -> out.u8(1).u8('a'.code)
                        1 -> out.u8(0)
                        else -> out.u16(0xC000 or Arb.int(0..(DnsParser.HEADER_LENGTH + size * 2 + 4)).bind())
                    }
                }
                out.bytes()
            }
            PropTest.forAll(soup) { bytes ->
                DnsParser.parse(bytes)?.resolutions()
            }
            // 藏起来的全是指针，每个指向这一堆里随机的一个: 没有一个能读到结尾，一定绕回来。怎么读都读不成名字。
            val ring: Arb<Pair<ByteArray, Int>> = arbitrary {
                val size = Arb.int(1..40).bind()
                val out = Writer()
                for (i in 0 until size) out.u16(0xC000 or (HIDDEN_AT + 2 * Arb.int(0 until size).bind()))
                out.bytes() to 2 * Arb.int(0 until size).bind()
            }
            PropTest.forAll(ring) { (hidden, entry) ->
                assertNull(DnsParser.parse(pointingInto(hidden, entry)))
            }
        }
    }
}
