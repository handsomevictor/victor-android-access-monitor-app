package io.github.handsomevictor.accessmonitor.core.net

import io.github.handsomevictor.accessmonitor.core.net.NetSamples.hex
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.ip
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.referenceChecksum
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.referenceIpv4Checksum
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.referenceTransportChecksum
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.storedIpv4Checksum
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.storedTransportChecksum
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 校验和: 从头算、核对、增量更新（PT-11）。 */
class InternetChecksumTest {

    private fun parse(bytes: ByteArray): PacketHeader =
        PacketHeader().also { assertEquals(PacketVerdict.OK, it.parse(bytes, 0, bytes.size)) }

    // ---------------------------------------------------------------- 已知的值

    @Test
    fun `RFC 1071 里的例子`() {
        // RFC 1071 第 3 节: 00 01 f2 03 f4 f5 f6 f7 加起来是 0x2ddf0，折叠后 0xddf2，取反 0x220d。
        val data = hex("0001 f203 f4f5 f6f7")
        assertEquals(0x2ddf0L, InternetChecksum.sum(data, 0, data.size))
        assertEquals(0xddf2, InternetChecksum.fold(0x2ddf0L))
        assertEquals(0x220d, InternetChecksum.of(data, 0, data.size))
    }

    @Test
    fun `RFC 1624 里的例子`() {
        // RFC 1624 第 4 节: 校验和 0xDD2F，一个 16 位从 0x5555 改成 0x3285，新的校验和是 0x0000。
        assertEquals(0x0000, InternetChecksum.update(0xDD2F, 0x5555, 0x3285))
    }

    @Test
    fun `求和 - 奇数个字节时最后一个字节算高位；空的是 0；范围不对是 0`() {
        assertEquals(0x0100L, InternetChecksum.sum(hex("01"), 0, 1))
        assertEquals(0x0102L + 0x0300L, InternetChecksum.sum(hex("010203"), 0, 3))
        assertEquals(0x0203L, InternetChecksum.sum(hex("010203"), 1, 2))
        assertEquals(0L, InternetChecksum.sum(ByteArray(0), 0, 0))
        assertEquals(0xFFFF, InternetChecksum.of(ByteArray(0), 0, 0))
        assertEquals(0L, InternetChecksum.sum(hex("0102"), 1, 2))
        assertEquals(0L, InternetChecksum.sum(hex("0102"), -1, 2))
        assertEquals(0L, InternetChecksum.sum(hex("0102"), 0, -1))
    }

    @Test
    fun `折叠 - 进位绕回最低位，绕回以后再进位的也算`() {
        assertEquals(0, InternetChecksum.fold(0))
        assertEquals(0xFFFF, InternetChecksum.fold(0xFFFF))
        assertEquals(1, InternetChecksum.fold(0x10000))
        assertEquals(0xFFFF, InternetChecksum.fold(0x1FFFE))
        assertEquals(1, InternetChecksum.fold(0x1FFFF))
        assertEquals(0xFFFF, InternetChecksum.fold(0xFFFF_FFFFL))
    }

    @Test
    fun `和对照的写法算出来一样，65535 个 0xFF 也不会溢出`() {
        PropTest.forAll(NetSamples.bytes(0..300)) { data ->
            assertEquals(referenceChecksum(data), InternetChecksum.of(data, 0, data.size))
        }
        val most = ByteArray(65535) { 0xFF.toByte() }
        assertEquals(referenceChecksum(most), InternetChecksum.of(most, 0, most.size))
    }

    // ---------------------------------------------------------------- 整包

    @Test
    fun `构造出来的包 - 写着的校验和等于从头算的，核对通过`() {
        PropTest.forAll(NetSamples.packet) { packet ->
            val bytes = packet.toBytes()
            val header = parse(bytes)
            val udpWithout = packet.transport is UdpLayer && !packet.transport.checksummed
            if (!header.isIpv6) {
                assertEquals(referenceIpv4Checksum(bytes), storedIpv4Checksum(bytes))
                assertEquals(storedIpv4Checksum(bytes), InternetChecksum.ipv4Header(bytes, header))
                assertTrue(InternetChecksum.ipv4HeaderValid(bytes, header))
            }
            assertEquals(referenceTransportChecksum(bytes), InternetChecksum.transport(bytes, header))
            assertEquals(if (udpWithout) 0 else referenceTransportChecksum(bytes), storedTransportChecksum(bytes))
            assertTrue(InternetChecksum.transportValid(bytes, header))
        }
    }

    @Test
    fun `改掉任何一个字节，校验和都对不上`() {
        PropTest.forAll(NetSamples.packet, Arb.int(0..Int.MAX_VALUE), Arb.int(1..255)) { packet, position, change ->
            val bytes = packet.toBytes()
            val header = parse(bytes)
            val at = position % bytes.size
            val changed = bytes.copyOf().also { it[at] = (it[at] + change).toByte() }
            // 各段的位置还按原来的算: 这里只看"同样的位置上内容变了"。
            if (!header.isIpv6 && at < header.transportOffset) assertFalse(InternetChecksum.ipv4HeaderValid(changed, header))
            val inPseudoHeader = at >= header.sourceAddressOffset && at < header.sourceAddressOffset + 2 * header.addressLength
            val inSegment = at >= header.transportOffset
            // UDP 的校验和字段是 0 表示"没有校验和": 本来就没有的、或者这一改正好把字段改成 0 的，核对不出来，不算在内。
            val unchecked = header.isUdp && (u16(bytes, header.checksumOffset) == 0 || u16(changed, header.checksumOffset) == 0)
            if ((inPseudoHeader || inSegment) && !unchecked) {
                assertFalse(InternetChecksum.transportValid(changed, header))
            }
        }
    }

    @Test
    fun `重算并写回 - 把写坏的校验和改对；IPv6 没有头校验和，不动`() {
        PropTest.forAll(NetSamples.packet, Arb.int(1..0xFFFF)) { packet, noise ->
            val good = packet.toBytes()
            val header = parse(good)
            val bad = good.copyOf()
            if (!header.isIpv6) putU16(bad, 10, storedIpv4Checksum(good) xor noise)
            putU16(bad, header.checksumOffset, storedTransportChecksum(good) xor noise)
            InternetChecksum.writeIpv4Header(bad, header)
            InternetChecksum.writeTransport(bad, header)
            // 没有校验和的 UDP 重算以后有了校验和，别的都和原来一样。
            val expected = good.copyOf().also { putU16(it, header.checksumOffset, referenceTransportChecksum(good)) }
            assertArrayEquals(expected, bad)
        }
    }

    @Test
    fun `UDP 的校验和字段是 0 - IPv4 上算对，IPv6 上算不对`() {
        val v4 = Packet(Ipv4Layer(ip("10.0.0.2"), ip("203.0.113.5")), UdpLayer(5000, 9999, NetSamples.octets("6869"), checksummed = false)).toBytes()
        assertEquals(0, storedTransportChecksum(v4))
        assertTrue(InternetChecksum.transportValid(v4, parse(v4)))
        // 另外算过: 这个包要是有校验和，应该是 0x16d2。
        assertEquals(0x16d2, InternetChecksum.transport(v4, parse(v4)))

        val v6 = Packet(Ipv6Layer(ip("2001:db8::2"), ip("2001:db8::53")), UdpLayer(5000, 9999, NetSamples.octets("6869"))).toBytes()
        val header = parse(v6)
        assertTrue(InternetChecksum.transportValid(v6, header))
        putU16(v6, header.checksumOffset, 0)
        assertFalse(InternetChecksum.transportValid(v6, header))
    }

    /** 负载的最后两个字节正好让 UDP 的校验和算出 0 的包。 */
    private fun udpSummingToZero(ipv6: Boolean): ByteArray {
        val ipLayer: IpLayer = if (ipv6) Ipv6Layer(ip("2001:db8::2"), ip("2001:db8::53")) else Ipv4Layer(ip("10.0.0.2"), ip("192.0.2.9"))
        val probe = Packet(ipLayer, UdpLayer(4000, 53, NetSamples.octets("0102 0304 0000"))).toBytes()
        // 把最后一个 16 位从 0 改成"现在的校验和": 整段的和正好凑成 0xFFFF，取反是 0。
        val tail = storedTransportChecksum(probe)
        val payload = hex("0102 0304") + byteArrayOf((tail ushr 8).toByte(), tail.toByte())
        return Packet(ipLayer, UdpLayer(4000, 53, Octets.of(payload))).toBytes()
    }

    @Test
    fun `UDP 算出来是 0 的时候写成 0xFFFF`() {
        for (ipv6 in listOf(false, true)) {
            val bytes = udpSummingToZero(ipv6)
            val header = parse(bytes)
            assertEquals(0xFFFF, storedTransportChecksum(bytes))
            assertEquals(0xFFFF, InternetChecksum.transport(bytes, header))
            assertEquals(0xFFFF, referenceTransportChecksum(bytes))
            assertTrue(InternetChecksum.transportValid(bytes, header))
        }
    }

    // ---------------------------------------------------------------- PT-11

    @Test
    fun `PT-11 改写地址和端口后增量更新的校验和，等于从头计算的校验和`() {
        PropTest.forAll(NetSamples.packet, NetSamples.packet, NetSamples.ports) { packet, other, (sourcePort, destinationPort) ->
            val bytes = packet.toBytes()
            val header = parse(bytes)
            // 新地址取自另一个随机的包；协议族不一样时就把原来的两个地址对调。
            val sameFamily = (packet.ip is Ipv6Layer) == (other.ip is Ipv6Layer)
            val source = (if (sameFamily) other.ip.source else packet.ip.destination).toByteArray()
            val destination = (if (sameFamily) other.ip.destination else packet.ip.source).toByteArray()
            val udpWithout = packet.transport is UdpLayer && !packet.transport.checksummed

            assertTrue(NatRewriter.rewrite(bytes, header, source, 0, destination, 0, sourcePort, destinationPort))

            // 地址和端口都换了，别的字段没动。
            val after = parse(bytes)
            assertEquals(IpAddress.of(source), IpAddress.of(bytes, after.sourceAddressOffset, after.addressLength))
            assertEquals(IpAddress.of(destination), IpAddress.of(bytes, after.destinationAddressOffset, after.addressLength))
            assertEquals(sourcePort, after.sourcePort)
            assertEquals(destinationPort, after.destinationPort)
            assertEquals(sourcePort, header.sourcePort)
            assertEquals(destinationPort, header.destinationPort)

            // 增量更新的结果和从头算的一模一样。
            if (!after.isIpv6) {
                assertEquals(referenceIpv4Checksum(bytes), storedIpv4Checksum(bytes))
                assertTrue(InternetChecksum.ipv4HeaderValid(bytes, after))
            }
            assertEquals(if (udpWithout) 0 else referenceTransportChecksum(bytes), storedTransportChecksum(bytes))
            assertTrue(InternetChecksum.transportValid(bytes, after))
        }
    }

    @Test
    fun `PT-11 只改一个 16 位时，增量更新等于从头计算`() {
        PropTest.forAll(NetSamples.bytes(2..200), Arb.int(0..Int.MAX_VALUE), Arb.int(0..0xFFFF)) { data, position, word ->
            val even = if (data.size % 2 == 0) data else data.copyOf(data.size - 1)
            val at = position % (even.size / 2) * 2
            val before = InternetChecksum.of(even, 0, even.size)
            val old = u16(even, at)
            putU16(even, at, word)
            val fromScratch = InternetChecksum.of(even, 0, even.size)
            val incremental = InternetChecksum.update(before, old, word)
            // 反码里 0x0000 和 0xFFFF 是同一个数。只有数据全是 0 时从头算才会得到 0xFFFF。
            if (fromScratch == 0xFFFF) {
                assertTrue(incremental == 0xFFFF || incremental == 0x0000)
            } else {
                assertEquals(fromScratch, incremental)
            }
        }
    }

    @Test
    fun `增量更新不会把原来就错的校验和改对`() {
        PropTest.forAll(NetSamples.packet, NetSamples.port, Arb.int(1..0xFFFE)) { packet, port, noise ->
            val bytes = packet.toBytes()
            val header = parse(bytes)
            val stored = storedTransportChecksum(bytes)
            // 没有校验和的 UDP 没有"错的校验和"可言。
            if (stored != 0 || !header.isUdp) {
                // 加一个不是 0 也不是 0xFFFF 的数（反码加法），校验和一定变成另一个数。
                putU16(bytes, header.checksumOffset, InternetChecksum.fold(stored.toLong() + noise))
                assertFalse(InternetChecksum.transportValid(bytes, header))
                assertTrue(NatRewriter.outbound(bytes, header, port))
                assertFalse(InternetChecksum.transportValid(bytes, parse(bytes)))
            }
        }
    }
}
