package io.github.handsomevictor.accessmonitor.core.net

import io.github.handsomevictor.accessmonitor.core.net.NetSamples.hex
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.ip
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.octets
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** IP、TCP、UDP 头的解析和构造（PT-10），以及各种坏包。 */
class PacketCodecTest {

    private fun parse(bytes: ByteArray): PacketHeader = PacketHeader().also { it.parse(bytes, 0, bytes.size) }

    private fun verdict(bytes: ByteArray): PacketVerdict = parse(bytes).verdict

    // ---------------------------------------------------------------- 手工排的样本

    /**
     * 一个 IPv4 上的 TCP SYN: 10.0.0.2:51000 → 192.0.2.10:443，带常见的 5 个选项（MSS、SACK、时间戳、NOP、窗口扩大）。
     * 按 RFC 791、RFC 9293 的头格式手工排的；两个校验和用另外写的程序算过。
     */
    private val tcpSyn = hex(
        """
        45 00 00 3c  1c 46 40 00  40 06 52 6a  0a 00 00 02  c0 00 02 0a
        c7 38 01 bb  00 00 03 e8  00 00 00 00  a0 02 ff ff  af 17 00 00
        02 04 05 b4  04 02 08 0a  00 00 00 01  00 00 00 00  01 03 03 07
        """,
    )

    /**
     * 一个 IPv6 上的 UDP: [2001:db8::2]:40000 → [2001:db8::53]:53，负载是查 example.com 的 A 记录的 DNS 查询。
     * 按 RFC 8200、RFC 768、RFC 1035 手工排的；校验和用另外写的程序算过。
     */
    private val dnsQueryOverIpv6 = hex(
        """
        60 00 00 00  00 25 11 40
        20 01 0d b8 00 00 00 00 00 00 00 00 00 00 00 02
        20 01 0d b8 00 00 00 00 00 00 00 00 00 00 00 53
        9c 40 00 35  00 25 25 c6
        12 34 01 00 00 01 00 00 00 00 00 00
        07 65 78 61 6d 70 6c 65 03 63 6f 6d 00  00 01 00 01
        """,
    )

    /** IPv4 上没有校验和的 UDP: 10.0.0.2:5000 → 203.0.113.5:9999，负载是两个字节。 */
    private val udpWithoutChecksum = hex(
        """
        45 00 00 1e  00 00 40 00  40 11 f4 c7  0a 00 00 02  cb 00 71 05
        13 88 27 0f  00 0a 00 00  68 69
        """,
    )

    @Test
    fun `IPv4 上的 TCP SYN - 每个字段都读对`() {
        val header = parse(tcpSyn)
        assertEquals(PacketVerdict.OK, header.verdict)
        assertEquals(4, header.version)
        assertFalse(header.isIpv6)
        assertEquals(60, header.totalLength)
        assertEquals(IpProtocol.TCP, header.protocol)
        assertTrue(header.isTcp)
        assertFalse(header.isUdp)
        assertEquals(12, header.sourceAddressOffset)
        assertEquals(16, header.destinationAddressOffset)
        assertEquals(4, header.addressLength)
        assertEquals(ip("10.0.0.2"), IpAddress.of(tcpSyn, header.sourceAddressOffset, 4))
        assertEquals(ip("192.0.2.10"), IpAddress.of(tcpSyn, header.destinationAddressOffset, 4))
        assertEquals(20, header.transportOffset)
        assertEquals(40, header.transportLength)
        assertEquals(51000, header.sourcePort)
        assertEquals(443, header.destinationPort)
        assertEquals(TcpFlags.SYN, header.tcpFlags)
        assertTrue(header.isTcpOpening)
        assertEquals(60, header.payloadOffset)
        assertEquals(0, header.payloadLength)
        assertEquals(36, header.checksumOffset)
    }

    @Test
    fun `IPv4 上的 TCP SYN - 读成字段再写回去和原来一样`() {
        val expected = Packet(
            Ipv4Layer(ip("10.0.0.2"), ip("192.0.2.10"), identification = 0x1c46),
            TcpLayer(
                sourcePort = 51000,
                destinationPort = 443,
                sequence = 1000,
                flags = TcpFlags.SYN,
                options = octets("020405b4 0402 080a0000000100000000 01 030307"),
            ),
        )
        assertEquals(expected, PacketCodec.decode(tcpSyn))
        assertArrayEquals(tcpSyn, expected.toBytes())
    }

    @Test
    fun `IPv6 上的 UDP - 每个字段都读对，负载就是那个 DNS 查询`() {
        val header = parse(dnsQueryOverIpv6)
        assertEquals(PacketVerdict.OK, header.verdict)
        assertEquals(6, header.version)
        assertTrue(header.isIpv6)
        assertEquals(77, header.totalLength)
        assertTrue(header.isUdp)
        assertEquals(16, header.addressLength)
        assertEquals(ip("2001:db8::2"), IpAddress.of(dnsQueryOverIpv6, header.sourceAddressOffset, 16))
        assertEquals(ip("2001:db8::53"), IpAddress.of(dnsQueryOverIpv6, header.destinationAddressOffset, 16))
        assertEquals(40, header.transportOffset)
        assertEquals(37, header.transportLength)
        assertEquals(40000, header.sourcePort)
        assertEquals(53, header.destinationPort)
        assertEquals(0, header.tcpFlags)
        assertFalse(header.isTcpOpening)
        assertEquals(48, header.payloadOffset)
        assertEquals(29, header.payloadLength)
        assertEquals(46, header.checksumOffset)

        val query = DnsParser.parse(dnsQueryOverIpv6, header.payloadOffset, header.payloadLength)!!
        assertEquals(listOf(DnsQuestion("example.com", DnsType.A)), query.questions)
        assertFalse(query.isResponse)
    }

    @Test
    fun `IPv6 上的 UDP - 读成字段再写回去和原来一样`() {
        val expected = Packet(
            Ipv6Layer(ip("2001:db8::2"), ip("2001:db8::53")),
            UdpLayer(40000, 53, Octets.of(dnsQueryOverIpv6, 48, 29)),
        )
        assertEquals(expected, PacketCodec.decode(dnsQueryOverIpv6))
        assertArrayEquals(dnsQueryOverIpv6, expected.toBytes())
    }

    @Test
    fun `IPv4 上没有校验和的 UDP - 读出来是没有，写回去还是 0`() {
        val expected = Packet(
            Ipv4Layer(ip("10.0.0.2"), ip("203.0.113.5")),
            UdpLayer(5000, 9999, Octets.of(NetSamples.ascii("hi")), checksummed = false),
        )
        assertEquals(expected, PacketCodec.decode(udpWithoutChecksum))
        assertArrayEquals(udpWithoutChecksum, expected.toBytes())
        assertEquals(2, parse(udpWithoutChecksum).payloadLength)
    }

    // ---------------------------------------------------------------- PT-10

    @Test
    fun `PT-10 构造、解析、再构造，字节完全相同`() {
        PropTest.forAll(NetSamples.packet) { packet ->
            val bytes = packet.toBytes()
            val decoded = PacketCodec.decode(bytes)
            assertEquals(packet, decoded)
            assertArrayEquals(bytes, decoded!!.toBytes())
        }
    }

    @Test
    fun `PT-10 构造出来的包解析得通，各段的位置和长度对得上，校验和是对的`() {
        PropTest.forAll(NetSamples.packet) { packet ->
            val bytes = packet.toBytes()
            val header = parse(bytes)
            assertEquals(PacketVerdict.OK, header.verdict)
            assertEquals(bytes.size, header.totalLength)
            assertEquals(packet.ip is Ipv6Layer, header.isIpv6)
            assertEquals(packet.transport is TcpLayer, header.isTcp)
            assertEquals(packet.transport.sourcePort, header.sourcePort)
            assertEquals(packet.transport.destinationPort, header.destinationPort)
            assertEquals(packet.transport.payload.size, header.payloadLength)
            assertEquals(bytes.size, header.payloadOffset + header.payloadLength)
            assertEquals(packet.ip.source, IpAddress.of(bytes, header.sourceAddressOffset, header.addressLength))
            assertEquals(packet.ip.destination, IpAddress.of(bytes, header.destinationAddressOffset, header.addressLength))
            assertEquals(packet.transport.payload, Octets.of(bytes, header.payloadOffset, header.payloadLength))
            if (!header.isIpv6) assertTrue(InternetChecksum.ipv4HeaderValid(bytes, header))
            assertTrue(InternetChecksum.transportValid(bytes, header))
        }
    }

    @Test
    fun `PT-10 包放在数组中间、后面还有别的字节时，解析结果只是整体挪了位置`() {
        PropTest.forAll(NetSamples.packet, Arb.int(0..40), Arb.int(0..40)) { packet, before, after ->
            val bytes = packet.toBytes()
            val padded = ByteArray(before) { 0x55 } + bytes + ByteArray(after) { 0x66 }
            val plain = parse(bytes)
            val moved = PacketHeader()
            // 给的长度包括后面多出来的字节: 以 IP 头里写的长度为准。
            assertEquals(PacketVerdict.OK, moved.parse(padded, before, bytes.size + after))
            assertEquals(plain.totalLength, moved.totalLength)
            assertEquals(plain.transportOffset + before, moved.transportOffset)
            assertEquals(plain.payloadOffset + before, moved.payloadOffset)
            assertEquals(plain.payloadLength, moved.payloadLength)
            assertEquals(plain.sourceAddressOffset + before, moved.sourceAddressOffset)
            assertEquals(plain.checksumOffset + before, moved.checksumOffset)
            assertEquals(packet, PacketCodec.decode(padded, before, bytes.size + after))
        }
    }

    @Test
    fun `任意字节都不会让解析抛异常，改坏的包也不会`() {
        PropTest.forAll(NetSamples.bytes(0..120), Arb.int(0..130), Arb.int(-5..130)) { bytes, offset, length ->
            PacketHeader().parse(bytes, offset, length)
            PacketCodec.decode(bytes, offset, length)
            // 开头换成 4 或 6，让解析走得更深。
            for (first in listOf(0x45, 0x46, 0x4f, 0x60)) {
                val shaped = if (bytes.isEmpty()) bytes else bytes.copyOf().also { it[0] = first.toByte() }
                PacketHeader().parse(shaped, 0, shaped.size)
                PacketCodec.decode(shaped)
            }
        }
        PropTest.forAll(NetSamples.packet, NetSamples.damage) { packet, damage ->
            val damaged = NetSamples.damaged(packet.toBytes(), damage)
            val header = parse(damaged)
            PacketCodec.decode(damaged)
            // 解析说可以处理的包，各段一定都在给的范围里。
            if (header.verdict == PacketVerdict.OK) {
                assertTrue(header.totalLength <= damaged.size)
                assertTrue(header.transportOffset + header.transportLength <= header.totalLength)
                assertTrue(header.payloadOffset >= header.transportOffset && header.payloadLength >= 0)
                assertTrue(header.payloadOffset + header.payloadLength <= header.totalLength)
            }
        }
    }

    // ---------------------------------------------------------------- 长度的规则

    @Test
    fun `范围不在数组里、长度不够固定的头 - 太短`() {
        assertEquals(PacketVerdict.TOO_SHORT, PacketHeader().parse(tcpSyn, -1, 10))
        assertEquals(PacketVerdict.TOO_SHORT, PacketHeader().parse(tcpSyn, 0, tcpSyn.size + 1))
        assertEquals(PacketVerdict.TOO_SHORT, PacketHeader().parse(tcpSyn, 50, 20))
        assertEquals(PacketVerdict.TOO_SHORT, PacketHeader().parse(tcpSyn, 0, -1))
        assertEquals(PacketVerdict.TOO_SHORT, PacketHeader().parse(tcpSyn, 0, 0))
        assertEquals(PacketVerdict.TOO_SHORT, PacketHeader().parse(tcpSyn, 0, 19))
        assertEquals(PacketVerdict.TOO_SHORT, PacketHeader().parse(dnsQueryOverIpv6, 0, 39))
        assertEquals(PacketVerdict.TOO_SHORT, verdict(ByteArray(0)))
    }

    @Test
    fun `版本号不是 4 或 6 - 不是 IP`() {
        for (first in listOf(0x00, 0x15, 0x55, 0x75, 0xf5)) {
            assertEquals(PacketVerdict.NOT_IP, verdict(tcpSyn.copyOf().also { it[0] = first.toByte() }), "首字节 $first")
        }
        val header = parse(tcpSyn.copyOf().also { it[0] = 0x55 })
        assertEquals(0, header.version)
        assertEquals(-1, header.protocol)
    }

    @Test
    fun `头里写的长度比拿到的多 - 截断`() {
        assertEquals(PacketVerdict.TRUNCATED, PacketHeader().parse(tcpSyn, 0, 59))
        assertEquals(PacketVerdict.TRUNCATED, PacketHeader().parse(tcpSyn, 0, 20))
        assertEquals(PacketVerdict.TRUNCATED, verdict(tcpSyn.copyOf().also { putU16(it, 2, 61) }))
        assertEquals(PacketVerdict.TRUNCATED, PacketHeader().parse(dnsQueryOverIpv6, 0, 76))
        assertEquals(PacketVerdict.TRUNCATED, verdict(dnsQueryOverIpv6.copyOf().also { putU16(it, 4, 38) }))
    }

    @Test
    fun `头里写的长度比拿到的少 - 以头里写的为准，尾巴不看`() {
        val padded = tcpSyn + ByteArray(6) { 0x7f }
        val header = parse(padded)
        assertEquals(PacketVerdict.OK, header.verdict)
        assertEquals(60, header.totalLength)
        assertEquals(0, header.payloadLength)
        assertTrue(InternetChecksum.transportValid(padded, header))

        // IP 头把自己写短了 4 个字节: 负载少 4 个字节，校验和自然对不上，但解析照这个长度走。
        val shorter = parse(dnsQueryOverIpv6.copyOf().also { putU16(it, 4, 37 - 4) })
        assertEquals(PacketVerdict.BAD_TRANSPORT, shorter.verdict)
    }

    @Test
    fun `IPv4 - IHL 小于 5、总长度比头还短、选项伸到包外面`() {
        assertEquals(PacketVerdict.BAD_IP_HEADER, verdict(tcpSyn.copyOf().also { it[0] = 0x44 }))
        assertEquals(PacketVerdict.BAD_IP_HEADER, verdict(tcpSyn.copyOf().also { it[0] = 0x40 }))
        assertEquals(PacketVerdict.BAD_IP_HEADER, verdict(tcpSyn.copyOf().also { putU16(it, 2, 19) }))
        // IHL 是 15（60 字节的头），总长度只有 40。
        assertEquals(PacketVerdict.BAD_IP_HEADER, verdict(tcpSyn.copyOf().also { it[0] = 0x4f; putU16(it, 2, 40) }))
    }

    @Test
    fun `IPv4 分片 - MF 置位或者偏移不是 0 的都不处理，只有 DF 的不算`() {
        assertEquals(PacketVerdict.FRAGMENT, verdict(tcpSyn.copyOf().also { putU16(it, 6, 0x2000) }))
        assertEquals(PacketVerdict.FRAGMENT, verdict(tcpSyn.copyOf().also { putU16(it, 6, 0x0001) }))
        assertEquals(PacketVerdict.FRAGMENT, verdict(tcpSyn.copyOf().also { putU16(it, 6, 0x5fff) }))
        assertEquals(PacketVerdict.OK, verdict(tcpSyn.copyOf().also { putU16(it, 6, 0x0000) }))
        // 保留位不影响。
        assertEquals(PacketVerdict.OK, verdict(tcpSyn.copyOf().also { putU16(it, 6, 0xc000) }))
        // 分片的包，IP 层的字段可用。
        val header = parse(tcpSyn.copyOf().also { putU16(it, 6, 0x2000) })
        assertEquals(60, header.totalLength)
        assertEquals(IpProtocol.TCP, header.protocol)
        assertEquals(12, header.sourceAddressOffset)
        assertNull(PacketCodec.decode(tcpSyn.copyOf().also { putU16(it, 6, 0x2000) }))
    }

    private fun ipv4WithOptions(options: String): ByteArray =
        Packet(Ipv4Layer(ip("10.0.0.2"), ip("192.0.2.10"), options = octets(options)), UdpLayer(1000, 2000, octets("01"))).toBytes()

    @Test
    fun `IPv4 选项 - 合法的跳过去，源路由不处理，排不下的算头坏了`() {
        val withOptions = ipv4WithOptions("94040000 01010101")
        val header = parse(withOptions)
        assertEquals(PacketVerdict.OK, header.verdict)
        assertEquals(28, header.transportOffset)
        assertEquals(1, header.payloadLength)
        // 结束标记之后的字节不看。
        assertEquals(PacketVerdict.OK, verdict(ipv4WithOptions("00 830000")))
        // 宽松源路由（131）和严格源路由（137）。
        assertEquals(PacketVerdict.UNSUPPORTED, verdict(ipv4WithOptions("83070400000000 00")))
        assertEquals(PacketVerdict.UNSUPPORTED, verdict(ipv4WithOptions("01 89070400000000")))
        // 选项的长度小于 2、长度伸到头外面、只剩一个字节放不下长度。
        assertEquals(PacketVerdict.BAD_IP_HEADER, verdict(ipv4WithOptions("94010000")))
        assertEquals(PacketVerdict.BAD_IP_HEADER, verdict(ipv4WithOptions("94050000")))
        assertEquals(PacketVerdict.BAD_IP_HEADER, verdict(ipv4WithOptions("01010194")))
    }

    // ---------------------------------------------------------------- IPv6 扩展头

    private val padding8 = Ipv6Extension(IpProtocol.HOP_BY_HOP, octets("010400000000"))

    private fun ipv6With(vararg extensions: Ipv6Extension): ByteArray =
        Packet(Ipv6Layer(ip("2001:db8::2"), ip("2001:db8::53"), extensions = extensions.toList()), UdpLayer(40000, 53, octets("0102"))).toBytes()

    @Test
    fun `IPv6 - 跳过逐跳选项、路由、目的选项，找到上层协议`() {
        val bytes = ipv6With(
            padding8,
            Ipv6Extension(IpProtocol.DESTINATION_OPTIONS, octets("010c" + "00".repeat(12))),
            Ipv6Extension(IpProtocol.ROUTING, octets("000000000000")),
            Ipv6Extension(IpProtocol.DESTINATION_OPTIONS, octets("010400000000")),
        )
        val header = parse(bytes)
        assertEquals(PacketVerdict.OK, header.verdict)
        assertEquals(IpProtocol.UDP, header.protocol)
        assertEquals(40 + 8 + 16 + 8 + 8, header.transportOffset)
        assertEquals(2, header.payloadLength)
        assertTrue(InternetChecksum.transportValid(bytes, header))
        assertEquals(4, (PacketCodec.decode(bytes)!!.ip as Ipv6Layer).extensions.size)
    }

    @Test
    fun `IPv6 - 分片头不处理，路由头没走完的不处理，不认识的扩展头不处理`() {
        // 把"下一个头"改成分片头（44）。
        val fragment = parse(ipv6With().also { it[6] = 44 })
        assertEquals(PacketVerdict.FRAGMENT, fragment.verdict)
        assertEquals(IpProtocol.FRAGMENT, fragment.protocol)
        assertEquals(50, fragment.totalLength)
        // 扩展头后面跟着分片头。
        assertEquals(PacketVerdict.FRAGMENT, verdict(ipv6With(padding8).also { it[40] = 44 }))
        // 路由头的剩余段数不是 0。
        val routed = ipv6With(Ipv6Extension(IpProtocol.ROUTING, octets("000100000000")))
        assertEquals(PacketVerdict.UNSUPPORTED, verdict(routed))
        assertEquals(IpProtocol.ROUTING, parse(routed).protocol)
        // 认证头（51）、ICMPv6（58）、没有上层（59）。
        for (next in listOf(51, 58, 59)) {
            val header = parse(ipv6With().also { it[6] = next.toByte() })
            assertEquals(PacketVerdict.UNSUPPORTED, header.verdict)
            assertEquals(next, header.protocol)
        }
    }

    @Test
    fun `IPv6 - 扩展头排不下、长度伸到包外面、个数太多`() {
        // 负载只有 4 个字节，放不下一个 8 字节的扩展头。
        val tiny = ipv6With().copyOf(44).also { it[6] = 0; putU16(it, 4, 4) }
        assertEquals(PacketVerdict.BAD_IP_HEADER, verdict(tiny))
        // 扩展头说自己有 2048 字节。
        assertEquals(PacketVerdict.BAD_IP_HEADER, verdict(ipv6With(padding8).also { it[41] = 0xff.toByte() }))
        // 正好到上限的可以，多一个不行。
        val most = Array(PacketHeader.MAX_IPV6_EXTENSIONS) { padding8 }
        assertEquals(PacketVerdict.OK, verdict(ipv6With(*most)))
        assertEquals(PacketVerdict.BAD_IP_HEADER, verdict(ipv6With(*most, padding8)))
        // 一长串"下一个还是逐跳选项"的扩展头，一直排到包的结尾: 走到上限或者排不下就停。
        val chain = ByteArray(40 + 8 * 5).also {
            it[0] = 0x60
            putU16(it, 4, 8 * 5)
        }
        assertEquals(PacketVerdict.BAD_IP_HEADER, verdict(chain))
    }

    @Test
    fun `IPv6 - 负载长度是 0 的包只有头，上层的头不完整`() {
        val header = parse(dnsQueryOverIpv6.copyOf().also { putU16(it, 4, 0) })
        assertEquals(PacketVerdict.BAD_TRANSPORT, header.verdict)
        assertEquals(40, header.totalLength)
    }

    // ---------------------------------------------------------------- TCP 和 UDP 的头

    @Test
    fun `TCP - 数据偏移小于 5、伸到包外面、头不够 20 字节`() {
        assertEquals(PacketVerdict.BAD_TRANSPORT, verdict(tcpSyn.copyOf().also { it[32] = 0x40 }))
        assertEquals(PacketVerdict.BAD_TRANSPORT, verdict(tcpSyn.copyOf().also { it[32] = 0x00 }))
        // 数据偏移 11（44 字节），段只有 40 字节。
        assertEquals(PacketVerdict.BAD_TRANSPORT, verdict(tcpSyn.copyOf().also { it[32] = 0xb0.toByte() }))
        // IP 的负载只有 19 字节。
        assertEquals(PacketVerdict.BAD_TRANSPORT, verdict(tcpSyn.copyOf(39).also { putU16(it, 2, 39) }))
        // 数据偏移正好等于段长: 没有负载，可以。
        assertEquals(PacketVerdict.OK, verdict(tcpSyn))
    }

    @Test
    fun `TCP - 标志位`() {
        fun flags(value: Int): PacketHeader = parse(tcpSyn.copyOf().also { it[33] = value.toByte() })
        assertTrue(flags(TcpFlags.SYN).isTcpOpening)
        assertFalse(flags(TcpFlags.SYN or TcpFlags.ACK).isTcpOpening)
        assertFalse(flags(TcpFlags.ACK).isTcpOpening)
        assertEquals(TcpFlags.FIN or TcpFlags.ACK, flags(0x11).tcpFlags)
        assertEquals(TcpFlags.RST, flags(0x04).tcpFlags)
        assertEquals(TcpFlags.PSH or TcpFlags.ACK or TcpFlags.URG, flags(0x38).tcpFlags)
        assertEquals(0xff, flags(0xff).tcpFlags)
    }

    @Test
    fun `UDP - 长度小于 8、比 IP 负载长的不行；比 IP 负载短的以 UDP 头为准`() {
        for (length in listOf(0, 7)) {
            assertEquals(PacketVerdict.BAD_TRANSPORT, verdict(udpWithoutChecksum.copyOf().also { putU16(it, 24, length) }), "长度 $length")
        }
        assertEquals(PacketVerdict.BAD_TRANSPORT, verdict(udpWithoutChecksum.copyOf().also { putU16(it, 24, 11) }))
        // IP 的负载只有 7 字节。
        assertEquals(PacketVerdict.BAD_TRANSPORT, verdict(udpWithoutChecksum.copyOf(27).also { putU16(it, 2, 27) }))

        val shorter = parse(udpWithoutChecksum.copyOf().also { putU16(it, 24, 9) })
        assertEquals(PacketVerdict.OK, shorter.verdict)
        assertEquals(9, shorter.transportLength)
        assertEquals(1, shorter.payloadLength)

        val empty = parse(udpWithoutChecksum.copyOf().also { putU16(it, 24, 8) })
        assertEquals(PacketVerdict.OK, empty.verdict)
        assertEquals(0, empty.payloadLength)
    }

    @Test
    fun `上层不是 TCP 或 UDP 的 IPv4 包不处理`() {
        for (protocol in listOf(1, 2, 47, 50, 255)) {
            val header = parse(tcpSyn.copyOf().also { it[9] = protocol.toByte() })
            assertEquals(PacketVerdict.UNSUPPORTED, header.verdict)
            assertEquals(protocol, header.protocol)
        }
    }

    @Test
    fun `最大的端口和空的负载`() {
        val packet = Packet(Ipv4Layer(ip("10.0.0.2"), ip("198.51.100.1")), UdpLayer(0xFFFF, 0xFFFF))
        val header = parse(packet.toBytes())
        assertEquals(0xFFFF, header.sourcePort)
        assertEquals(0xFFFF, header.destinationPort)
        assertEquals(0, header.payloadLength)
        assertEquals(packet, PacketCodec.decode(packet.toBytes()))
    }

    @Test
    fun `同一个头对象可以反复用，上一次的结果不会留下来`() {
        val header = PacketHeader()
        assertEquals(PacketVerdict.OK, header.parse(tcpSyn, 0, tcpSyn.size))
        assertEquals(PacketVerdict.NOT_IP, header.parse(ByteArray(40), 0, 40))
        assertEquals(0, header.version)
        assertEquals(0, header.sourcePort)
        assertEquals(0, header.tcpFlags)
        assertEquals(0, header.totalLength)
        assertEquals(PacketVerdict.OK, header.parse(dnsQueryOverIpv6, 0, dnsQueryOverIpv6.size))
        assertEquals(0, header.tcpFlags)
        assertEquals(53, header.destinationPort)
    }

    // ---------------------------------------------------------------- 构造

    @Test
    fun `字段不合法的包构造不出来`() {
        val v4 = ip("10.0.0.2")
        val v6 = ip("2001:db8::2")
        assertThrows(IllegalArgumentException::class.java) { Ipv4Layer(v4, v6) }
        assertThrows(IllegalArgumentException::class.java) { Ipv6Layer(v4, v6) }
        assertThrows(IllegalArgumentException::class.java) { Ipv4Layer(v4, v4, timeToLive = 256) }
        assertThrows(IllegalArgumentException::class.java) { Ipv4Layer(v4, v4, options = octets("010101")) }
        assertThrows(IllegalArgumentException::class.java) { Ipv4Layer(v4, v4, options = octets("01".repeat(44))) }
        assertThrows(IllegalArgumentException::class.java) { Ipv6Layer(v6, v6, flowLabel = 0x100000) }
        assertThrows(IllegalArgumentException::class.java) { Ipv6Extension(IpProtocol.TCP, octets("010400000000")) }
        assertThrows(IllegalArgumentException::class.java) { Ipv6Extension(IpProtocol.HOP_BY_HOP, octets("0104000000")) }
        assertThrows(IllegalArgumentException::class.java) { TcpLayer(-1, 80) }
        assertThrows(IllegalArgumentException::class.java) { TcpLayer(80, 80, sequence = 0x1_0000_0000L) }
        assertThrows(IllegalArgumentException::class.java) { TcpLayer(80, 80, options = octets("0101")) }
        assertThrows(IllegalArgumentException::class.java) { UdpLayer(80, 65536) }
        // IPv6 上的 UDP 不能没有校验和。
        assertThrows(IllegalArgumentException::class.java) { Packet(Ipv6Layer(v6, v6), UdpLayer(1, 2, checksummed = false)) }
        // 长度字段放不下。
        val big = Octets.of(ByteArray(65535 - 20 - 8 + 1))
        assertThrows(IllegalArgumentException::class.java) { Packet(Ipv4Layer(v4, v4), UdpLayer(1, 2, big)) }
        assertThrows(IllegalArgumentException::class.java) { Octets.of(ByteArray(4), 2, 3) }
    }

    @Test
    fun `最长的包 - IPv4 和 IPv6 都正好放得下`() {
        val v4 = Packet(Ipv4Layer(ip("10.0.0.2"), ip("192.0.2.1")), UdpLayer(1, 2, Octets.of(ByteArray(65535 - 20 - 8) { it.toByte() })))
        assertEquals(65535, v4.toBytes().size)
        assertEquals(v4, PacketCodec.decode(v4.toBytes()))
        assertEquals(NetSamples.referenceTransportChecksum(v4.toBytes()), NetSamples.storedTransportChecksum(v4.toBytes()))

        val v6 = Packet(Ipv6Layer(ip("2001:db8::2"), ip("2001:db8::1")), TcpLayer(1, 2, payload = Octets.of(ByteArray(65535 - 20) { 0xFF.toByte() })))
        assertEquals(40 + 65535, v6.toBytes().size)
        assertEquals(v6, PacketCodec.decode(v6.toBytes()))
        assertEquals(NetSamples.referenceTransportChecksum(v6.toBytes()), NetSamples.storedTransportChecksum(v6.toBytes()))
    }

    @Test
    fun `一段字节 - 相等按内容算，取值是 0 到 255`() {
        val a = octets("00ff10")
        assertEquals(a, Octets.of(hex("aa00ff10bb"), 1, 3))
        assertEquals(a.hashCode(), octets("00ff10").hashCode())
        assertFalse(a == octets("00ff11"))
        assertFalse(a.equals("00ff10"))
        assertEquals(255, a[1])
        assertEquals(3, a.size)
        assertEquals("00ff10", a.toString())
        assertArrayEquals(hex("00ff10"), a.toByteArray())
        assertEquals(Octets.EMPTY, Octets.of(ByteArray(0)))
    }

    // ---------------------------------------------------------------- 直接写 UDP 包

    @Test
    fun `直接写出来的 UDP 包和按字段构造的一样`() {
        PropTest.forAll(NetSamples.packet, Arb.int(0..9)) { sample, before ->
            val payload = sample.transport.payload.toByteArray()
            val source = sample.ip.source.toByteArray()
            val destination = sample.ip.destination.toByteArray()
            val expected = Packet(
                if (sample.ip is Ipv6Layer) Ipv6Layer(sample.ip.source, sample.ip.destination) else Ipv4Layer(sample.ip.source, sample.ip.destination),
                UdpLayer(sample.transport.sourcePort, sample.transport.destinationPort, sample.transport.payload),
            ).toBytes()

            val out = ByteArray(before + expected.size + 3) { 0x33 }
            val written = PacketCodec.writeUdp(
                out, before, source, 0, destination, 0, source.size,
                sample.transport.sourcePort, sample.transport.destinationPort, payload, 0, payload.size,
            )
            assertEquals(expected.size, written)
            assertArrayEquals(expected, out.copyOfRange(before, before + written))
            // 前后的字节没有动。
            assertTrue(out.take(before).all { it == 0x33.toByte() } && out.drop(before + written).all { it == 0x33.toByte() })
        }
    }

    @Test
    fun `直接写 UDP 包 - 排不下或者参数不对时什么都不写`() {
        val a = ip("10.0.0.2").toByteArray()
        val b = ip("192.0.2.1").toByteArray()
        val payload = ByteArray(10)
        val out = ByteArray(64)
        fun write(
            outOffset: Int = 0,
            addressLength: Int = 4,
            sourcePort: Int = 1,
            destinationPort: Int = 2,
            payloadOffset: Int = 0,
            payloadLength: Int = 10,
            target: ByteArray = out,
            data: ByteArray = payload,
        ): Int = PacketCodec.writeUdp(target, outOffset, a, 0, b, 0, addressLength, sourcePort, destinationPort, data, payloadOffset, payloadLength)

        assertEquals(38, write())
        assertEquals(-1, write(addressLength = 5))
        assertEquals(-1, write(addressLength = 16))
        assertEquals(-1, write(sourcePort = -1))
        assertEquals(-1, write(destinationPort = 65536))
        assertEquals(-1, write(payloadOffset = 1))
        assertEquals(-1, write(payloadLength = -1))
        assertEquals(-1, write(outOffset = 27))
        assertEquals(-1, write(outOffset = -1))
        assertEquals(-1, PacketCodec.writeUdp(out, 0, a, 1, b, 0, 4, 1, 2, payload, 0, 10))
        assertEquals(-1, PacketCodec.writeUdp(out, 0, a, 0, b, 1, 4, 1, 2, payload, 0, 10))
        // 负载太长，长度字段放不下。
        val huge = ByteArray(65535)
        val room = ByteArray(70000)
        assertEquals(-1, write(target = room, data = huge, payloadLength = 65535 - 20 - 8 + 1))
        assertEquals(65535, write(target = room, data = huge, payloadLength = 65535 - 20 - 8))
        assertTrue(out.drop(38).all { it == 0.toByte() })
    }
}
