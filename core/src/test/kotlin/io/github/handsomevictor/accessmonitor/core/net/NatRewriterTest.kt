package io.github.handsomevictor.accessmonitor.core.net

import io.github.handsomevictor.accessmonitor.core.net.NetSamples.ip
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.referenceIpv4Checksum
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.referenceTransportChecksum
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.storedIpv4Checksum
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.storedTransportChecksum
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.long
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** NAT 改写（PT-12）: App 的包绕到本机代理，代理的回包改回去。 */
class NatRewriterTest {

    private fun parse(bytes: ByteArray): PacketHeader =
        PacketHeader().also { assertEquals(PacketVerdict.OK, it.parse(bytes, 0, bytes.size)) }

    /** 改写以后的包: 校验和和从头算的一样（没有校验和的 UDP 还是 0）。 */
    private fun assertChecksumsExact(bytes: ByteArray, udpWithoutChecksum: Boolean) {
        val header = parse(bytes)
        if (!header.isIpv6) assertEquals(referenceIpv4Checksum(bytes), storedIpv4Checksum(bytes))
        assertEquals(if (udpWithoutChecksum) 0 else referenceTransportChecksum(bytes), storedTransportChecksum(bytes))
        assertTrue(InternetChecksum.transportValid(bytes, header))
    }

    /** 把 [packet] 的地址换成 [source] → [destination]，别的不变。 */
    private fun readdressed(packet: Packet, source: IpAddress, destination: IpAddress): IpLayer = when (val layer = packet.ip) {
        is Ipv4Layer -> layer.copy(source = source, destination = destination)
        is Ipv6Layer -> layer.copy(source = source, destination = destination)
    }

    private fun reported(transport: TransportLayer, sourcePort: Int, destinationPort: Int): TransportLayer = when (transport) {
        is TcpLayer -> transport.copy(sourcePort = sourcePort, destinationPort = destinationPort)
        is UdpLayer -> transport.copy(sourcePort = sourcePort, destinationPort = destinationPort)
    }

    // ---------------------------------------------------------------- 例子

    @Test
    fun `出方向 - 源和目的地址对调，目的端口换成代理的端口`() {
        val app = ip("10.0.0.2")
        val remote = ip("192.0.2.10")
        for (transport in listOf(
            TcpLayer(51000, 443, sequence = 7, flags = TcpFlags.SYN),
            UdpLayer(51000, 443, NetSamples.octets("0102030405")),
            UdpLayer(51000, 443, NetSamples.octets("0102030405"), checksummed = false),
        )) {
            val bytes = Packet(Ipv4Layer(app, remote), transport).toBytes()
            val header = parse(bytes)
            assertTrue(NatRewriter.outbound(bytes, header, 8123))
            assertEquals(8123, header.destinationPort)
            assertEquals(51000, header.sourcePort)
            // 改写的结果，就是按新的地址和端口从头构造出来的那个包。
            assertArrayEquals(Packet(Ipv4Layer(remote, app), reported(transport, 51000, 8123)).toBytes(), bytes)
        }
    }

    @Test
    fun `入方向 - 源和目的地址对调，源端口换回远端的端口，IPv6 也一样`() {
        val app = ip("2001:db8::2")
        val remote = ip("2001:db8:1::443")
        val reply = TcpLayer(8123, 51000, sequence = 99, acknowledgment = 8, flags = TcpFlags.SYN or TcpFlags.ACK)
        val bytes = Packet(Ipv6Layer(app, remote), reply).toBytes()
        val header = parse(bytes)
        assertTrue(NatRewriter.inbound(bytes, header, 443))
        assertEquals(443, header.sourcePort)
        assertEquals(51000, header.destinationPort)
        assertArrayEquals(Packet(Ipv6Layer(remote, app), reply.copy(sourcePort = 443)).toBytes(), bytes)
    }

    @Test
    fun `端口没变时只对调地址，校验和一个字节都不用动`() {
        val bytes = Packet(Ipv4Layer(ip("10.0.0.2"), ip("198.51.100.9")), TcpLayer(40000, 8123)).toBytes()
        val before = bytes.copyOf()
        assertTrue(NatRewriter.outbound(bytes, parse(bytes), 8123))
        assertEquals(storedIpv4Checksum(before), storedIpv4Checksum(bytes))
        assertEquals(storedTransportChecksum(before), storedTransportChecksum(bytes))
        assertChecksumsExact(bytes, udpWithoutChecksum = false)
    }

    @Test
    fun `不能处理的包不改，端口不对也不改`() {
        val good = Packet(Ipv4Layer(ip("10.0.0.2"), ip("192.0.2.10")), TcpLayer(51000, 443)).toBytes()
        val header = parse(good)
        val untouched = good.copyOf()
        assertFalse(NatRewriter.outbound(good, header, -1))
        assertFalse(NatRewriter.outbound(good, header, 65536))
        assertFalse(NatRewriter.inbound(good, header, 70000))
        val four = ByteArray(4)
        assertFalse(NatRewriter.rewrite(good, header, four, 0, four, 0, -1, 1))
        assertFalse(NatRewriter.rewrite(good, header, four, 0, four, 0, 1, 65536))
        assertFalse(NatRewriter.rewrite(good, header, four, 1, four, 0, 1, 1))
        assertFalse(NatRewriter.rewrite(good, header, four, 0, ByteArray(3), 0, 1, 1))
        // 新地址就是包里放地址的那一段: 会互相盖掉，不改。
        assertFalse(NatRewriter.rewrite(good, header, good, header.destinationAddressOffset, four, 0, 1, 1))
        assertFalse(NatRewriter.rewrite(good, header, four, 0, good, header.sourceAddressOffset, 1, 1))
        assertFalse(NatRewriter.rewrite(good, header, good, header.sourceAddressOffset - 3, four, 0, 1, 1))
        // 头是对一个更长的数组解析出来的: 这个数组放不下，不改。
        assertFalse(NatRewriter.outbound(good.copyOf(30), header, 8123))
        assertArrayEquals(untouched, good)

        // 分片、不是 TCP 或 UDP 的包。
        val fragment = good.copyOf().also { putU16(it, 6, 0x2000) }
        val fragmentHeader = PacketHeader().also { it.parse(fragment, 0, fragment.size) }
        assertFalse(NatRewriter.outbound(fragment, fragmentHeader, 8123))
        assertFalse(NatRewriter.inbound(fragment, fragmentHeader, 443))
        assertFalse(NatRewriter.rewrite(fragment, fragmentHeader, four, 0, four, 0, 1, 1))
        assertArrayEquals(good.copyOf().also { putU16(it, 6, 0x2000) }, fragment)
    }

    @Test
    fun `新地址放在同一个数组的别处时可以改`() {
        val packet = Packet(Ipv4Layer(ip("10.0.0.2"), ip("192.0.2.10")), TcpLayer(51000, 443)).toBytes()
        val room = packet + ip("198.51.100.1").toByteArray() + ip("203.0.113.77").toByteArray()
        val header = PacketHeader().also { it.parse(room, 0, packet.size) }
        assertTrue(NatRewriter.rewrite(room, header, room, packet.size, room, packet.size + 4, 1, 2))
        val expected = Packet(Ipv4Layer(ip("198.51.100.1"), ip("203.0.113.77")), TcpLayer(1, 2)).toBytes()
        assertArrayEquals(expected, room.copyOf(packet.size))
    }

    @Test
    fun `UDP 更新后算出 0 的时候写成 0xFFFF`() {
        // 先造一个校验和是 0xFFFF（算出来是 0）的包，把目的端口改掉再改回来: 中间不是 0xFFFF，改回来还是 0xFFFF。
        val ipLayer = Ipv4Layer(ip("10.0.0.2"), ip("192.0.2.9"))
        val probe = Packet(ipLayer, UdpLayer(4000, 53, NetSamples.octets("0102 0304 0000"))).toBytes()
        val tail = storedTransportChecksum(probe)
        val payload = NetSamples.hex("0102 0304") + byteArrayOf((tail ushr 8).toByte(), tail.toByte())
        val bytes = Packet(ipLayer, UdpLayer(4000, 53, Octets.of(payload))).toBytes()
        val original = bytes.copyOf()
        assertEquals(0xFFFF, storedTransportChecksum(bytes))

        val header = parse(bytes)
        val a = ipLayer.source.toByteArray()
        val b = ipLayer.destination.toByteArray()
        assertTrue(NatRewriter.rewrite(bytes, header, a, 0, b, 0, 4000, 54))
        assertEquals(0xFFFE, storedTransportChecksum(bytes))
        assertChecksumsExact(bytes, udpWithoutChecksum = false)
        assertTrue(NatRewriter.rewrite(bytes, header, a, 0, b, 0, 4000, 53))
        assertEquals(0xFFFF, storedTransportChecksum(bytes))
        assertArrayEquals(original, bytes)
    }

    // ---------------------------------------------------------------- PT-12

    @Test
    fun `PT-12 出方向改写再入方向改写，恢复原始的地址和端口`() {
        PropTest.forAll(NetSamples.packet, NetSamples.packet, NetSamples.port) { packet, replyShape, proxyPort ->
            val appAddress = packet.ip.source
            val remoteAddress = packet.ip.destination
            val appPort = packet.transport.sourcePort
            val remotePort = packet.transport.destinationPort
            val udpWithout = packet.transport is UdpLayer && !packet.transport.checksummed

            // 出方向: A:sp → R:dp 变成 R:sp → A:P。
            val outbound = packet.toBytes()
            val outboundHeader = parse(outbound)
            assertTrue(NatRewriter.outbound(outbound, outboundHeader, proxyPort))
            val rewritten = PacketCodec.decode(outbound)!!
            assertEquals(remoteAddress, rewritten.ip.source)
            assertEquals(appAddress, rewritten.ip.destination)
            assertEquals(appPort, rewritten.transport.sourcePort)
            assertEquals(proxyPort, rewritten.transport.destinationPort)
            assertChecksumsExact(outbound, udpWithout)
            // 除了地址和端口，别的都没动。
            assertEquals(Packet(readdressed(packet, remoteAddress, appAddress), reported(packet.transport, appPort, proxyPort)), rewritten)

            // 代理的回包是反过来的: A:P → R:sp。内容随便（取另一个随机包的负载和标志）。
            val replyTransport = reported(if (packet.transport is TcpLayer) tcpLike(replyShape) else udpLike(replyShape), proxyPort, appPort)
            val inbound = Packet(readdressed(packet, appAddress, remoteAddress), replyTransport).toBytes()
            val inboundHeader = parse(inbound)
            assertTrue(NatRewriter.inbound(inbound, inboundHeader, remotePort))

            // 入方向改写以后: R:dp → A:sp，正好是原始连接的另一头。
            val restored = PacketCodec.decode(inbound)!!
            assertEquals(remoteAddress, restored.ip.source)
            assertEquals(appAddress, restored.ip.destination)
            assertEquals(remotePort, restored.transport.sourcePort)
            assertEquals(appPort, restored.transport.destinationPort)
            assertEquals(remotePort, inboundHeader.sourcePort)
            assertChecksumsExact(inbound, udpWithoutChecksum = false)
        }
    }

    @Test
    fun `PT-12 同一个包改过去再改回来，每个字节都和原来一样`() {
        PropTest.forAll(NetSamples.packet, NetSamples.port) { packet, proxyPort ->
            val original = packet.toBytes()
            val bytes = original.copyOf()
            val header = parse(bytes)
            // 出方向的改写，再用它的逆操作（对调地址、把目的端口换回去）。
            assertTrue(NatRewriter.outbound(bytes, header, proxyPort))
            val a = packet.ip.source.toByteArray()
            val b = packet.ip.destination.toByteArray()
            assertTrue(NatRewriter.rewrite(bytes, header, a, 0, b, 0, packet.transport.sourcePort, packet.transport.destinationPort))
            assertArrayEquals(original, bytes)
        }
    }

    @Test
    fun `PT-12 会话表配合改写 - 回包按表里记的端口改回去`() {
        PropTest.forAll(NetSamples.packet, NetSamples.port) { packet, proxyPort ->
            val table = NatTable()
            val outbound = packet.toBytes()
            val header = parse(outbound)
            assertEquals(NatTable.Recorded.NEW, table.recordOutbound(outbound, header, nowMs = 1000))
            assertTrue(NatRewriter.outbound(outbound, header, proxyPort))

            // 代理接受连接: 对端是 R:sp，查到原来要去的端口。
            val peer = packet.ip.destination.toByteArray()
            assertEquals(packet.transport.destinationPort, table.lookup(peer, packet.transport.sourcePort, nowMs = 1001))

            // 代理的回包。
            val reply = Packet(
                readdressed(packet, packet.ip.source, packet.ip.destination),
                TcpLayer(proxyPort, packet.transport.sourcePort, flags = TcpFlags.SYN or TcpFlags.ACK),
            ).toBytes()
            val replyHeader = parse(reply)
            val remotePort = table.lookupInbound(reply, replyHeader, nowMs = 1002)
            assertEquals(packet.transport.destinationPort, remotePort)
            assertTrue(NatRewriter.inbound(reply, replyHeader, remotePort))
            val restored = PacketCodec.decode(reply)!!
            assertEquals(packet.ip.destination, restored.ip.source)
            assertEquals(packet.ip.source, restored.ip.destination)
            assertEquals(packet.transport.destinationPort, restored.transport.sourcePort)
            assertEquals(packet.transport.sourcePort, restored.transport.destinationPort)
        }
    }

    /**
     * 一条流后面的某个包: 内容借 [shape] 的，经过的时候用的代理端口是 [proxyPort]，
     * 离记下这条流过了 [elapsed] 毫秒。[answered] 表示这之前会话见过代理的回包，[closed] 表示这之前会话已经被关闭。
     */
    private class Later(val shape: Packet, val proxyPort: Int, val answered: Boolean, val closed: Boolean, val elapsed: Long)

    /**
     * 经过的时间不超过会话还查得到的期限: 关闭中的是停留时间，没关的里面见过回包的是过期时间、
     * 没见过的是"没人应的连接"的过期时间。两头的边界都会取到。
     */
    private val laterPackets: Arb<Later> = arbitrary {
        val answered = Arb.boolean().bind()
        val closed = Arb.boolean().bind()
        val limit = when {
            closed -> NatTable.DEFAULT_CLOSE_LINGER_MS
            answered -> NatTable.DEFAULT_IDLE_TIMEOUT_MS
            else -> NatTable.DEFAULT_UNANSWERED_TIMEOUT_MS
        }
        Later(NetSamples.packet.bind(), NetSamples.port.bind(), answered, closed, Arb.long(0L..limit).bind())
    }

    @Test
    fun `PT-12 记下一条流以后，它后面的包按出方向都查得到远端端口，改写过去再改回来还是原来的包`() {
        PropTest.forAll(NetSamples.packet, laterPackets) { first, later ->
            val appAddress = first.ip.source
            val remoteAddress = first.ip.destination
            val appPort = first.transport.sourcePort
            val remotePort = first.transport.destinationPort
            val proxyPort = later.proxyPort

            val table = NatTable()
            val opening = first.toBytes()
            assertEquals(NatTable.Recorded.NEW, table.recordOutbound(opening, parse(opening), nowMs = 1000))
            if (later.answered) {
                val answer = Packet(first.ip, reported(first.transport, proxyPort, appPort)).toBytes()
                assertEquals(remotePort, table.lookupInbound(answer, parse(answer), nowMs = 1000))
            }
            if (later.closed) assertTrue(table.close(remoteAddress.toByteArray(), appPort, remotePort, nowMs = 1000))
            val now = 1000 + later.elapsed

            // 同一条流后面的一个包: 地址和端口一样，别的（标志、序号、负载）随便。
            val shape = if (first.transport is TcpLayer) tcpLike(later.shape) else udpLike(later.shape)
            val next = Packet(first.ip, reported(shape, appPort, remotePort))
            val original = next.toBytes()
            val bytes = original.copyOf()
            val header = parse(bytes)
            val found = table.lookupOutbound(bytes, header, now)
            assertEquals(remotePort, found)
            // 查表不改包。
            assertArrayEquals(original, bytes)

            // 出方向: A:sp → R:dp 变成 R:sp → A:P。
            assertTrue(NatRewriter.outbound(bytes, header, proxyPort))
            assertEquals(Packet(readdressed(next, remoteAddress, appAddress), reported(next.transport, appPort, proxyPort)), PacketCodec.decode(bytes)!!)
            assertChecksumsExact(bytes, udpWithoutChecksum = false)
            // 再对调一次、把目的端口换回查到的那个，每个字节都和原来一样。
            assertTrue(NatRewriter.outbound(bytes, header, found))
            assertArrayEquals(original, bytes)

            // 同一个源端口、同一个远端地址、另一个目的端口的包是另一条连接的: 查不到。
            val elsewhere = Packet(first.ip, reported(next.transport, appPort, remotePort xor 1)).toBytes()
            assertEquals(NatTable.NOT_FOUND, table.lookupOutbound(elsewhere, parse(elsewhere), now))

            // 代理的回包 A:P → R:sp: 查到同一个端口，改写以后是 R:dp → A:sp，正好是原来那条连接的另一头。
            val reply = Packet(first.ip, reported(next.transport, proxyPort, appPort)).toBytes()
            val replyHeader = parse(reply)
            assertEquals(remotePort, table.lookupInbound(reply, replyHeader, now))
            assertTrue(NatRewriter.inbound(reply, replyHeader, remotePort))
            assertEquals(Packet(readdressed(next, remoteAddress, appAddress), reported(next.transport, remotePort, appPort)), PacketCodec.decode(reply)!!)
            assertChecksumsExact(reply, udpWithoutChecksum = false)
        }
    }

    /** 借 [shape] 的内容造一个 TCP 段或 UDP 报文（端口之后会换掉）。 */
    private fun tcpLike(shape: Packet): TcpLayer =
        shape.transport as? TcpLayer ?: TcpLayer(1, 2, payload = shape.transport.payload)

    private fun udpLike(shape: Packet): UdpLayer = UdpLayer(1, 2, shape.transport.payload)
}
