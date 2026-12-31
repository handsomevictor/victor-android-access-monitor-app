package io.github.handsomevictor.accessmonitor.capture

import io.github.handsomevictor.accessmonitor.core.net.IpAddress
import io.github.handsomevictor.accessmonitor.core.net.Ipv4Layer
import io.github.handsomevictor.accessmonitor.core.net.Ipv6Layer
import io.github.handsomevictor.accessmonitor.core.net.NatTable
import io.github.handsomevictor.accessmonitor.core.net.Octets
import io.github.handsomevictor.accessmonitor.core.net.Packet
import io.github.handsomevictor.accessmonitor.core.net.PacketCodec
import io.github.handsomevictor.accessmonitor.core.net.PacketHeader
import io.github.handsomevictor.accessmonitor.core.net.TcpFlags
import io.github.handsomevictor.accessmonitor.core.net.TcpLayer
import io.github.handsomevictor.accessmonitor.core.net.UdpLayer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 从网卡读到的每一个包该怎么办: 改写、交给 UDP、还是丢。 */
class PacketRouterTest {

    private val tun4 = IpAddress.parse("10.215.173.1")!!
    private val tun6 = IpAddress.parse("fd00:215:173::1")!!
    private val remote4 = IpAddress.parse("192.0.2.10")!!
    private val remote6 = IpAddress.parse("2001:db8::10")!!
    private val proxyPort = 40123
    private val nat = NatTable()
    private val udpSeen = ArrayList<Triple<Int, Int, Int>>()

    private fun router(v6: Boolean = true) = PacketRouter(nat, tun4.toByteArray(), if (v6) tun6.toByteArray() else null, proxyPort) { _, header, _ ->
        udpSeen += Triple(header.sourcePort, header.destinationPort, header.payloadLength)
    }

    private fun tcp(from: IpAddress, sourcePort: Int, to: IpAddress, port: Int, flags: Int, payload: String = ""): ByteArray {
        val ip = if (from.isIpv6) Ipv6Layer(from, to) else Ipv4Layer(from, to)
        return Packet(ip, TcpLayer(sourcePort, port, flags = flags, payload = Octets.of(payload.toByteArray()))).toBytes()
    }

    private fun udp(from: IpAddress, sourcePort: Int, to: IpAddress, port: Int, payload: String = "hi"): ByteArray {
        val ip = if (from.isIpv6) Ipv6Layer(from, to) else Ipv4Layer(from, to)
        return Packet(ip, UdpLayer(sourcePort, port, Octets.of(payload.toByteArray()))).toBytes()
    }

    /** 让路由器处理一个包。返回写回网卡的包（解析好的）；不写回是 null。 */
    private fun PacketRouter.handle(bytes: ByteArray, nowMs: Long = 0): Packet? {
        // 读网卡用的缓冲比包大。
        val buf = bytes.copyOf(bytes.size + 64)
        val length = route(buf, bytes.size, nowMs)
        if (length == 0) return null
        assertEquals(bytes.size, length)
        val decoded = PacketCodec.decode(buf, 0, length)
        assertNotNull(decoded)
        // 改写以后校验和还是对的: 照解析出来的内容重新造一个包，每个字节都一样。
        assertArrayEquals(decoded!!.toBytes(), buf.copyOf(length))
        return decoded
    }

    private fun Packet.ends(): List<Any> = listOf(ip.source, transport.sourcePort, ip.destination, transport.destinationPort)

    @Test
    fun `连接的第一个包 - 记一条会话，改写成从远端发给代理`() {
        val router = router()
        val out = router.handle(tcp(tun4, 50000, remote4, 443, TcpFlags.SYN))!!
        // A:sp → R:dp 变成 R:sp → A:P。
        assertEquals(listOf(remote4, 50000, tun4, proxyPort), out.ends())
        assertEquals(443, nat.lookup(remote4.toByteArray(), 50000, 0))
        assertEquals(1L, router.rewritten)
        assertEquals(0L, router.dropped)
    }

    @Test
    fun `代理的回包 - 查会话，改写成从远端原来的端口发给应用`() {
        val router = router()
        router.handle(tcp(tun4, 50000, remote4, 443, TcpFlags.SYN))
        val back = router.handle(tcp(tun4, proxyPort, remote4, 50000, TcpFlags.SYN or TcpFlags.ACK))!!
        // A:P → R:sp 变成 R:dp → A:sp。
        assertEquals(listOf(remote4, 443, tun4, 50000), back.ends())
        assertEquals(TcpFlags.SYN or TcpFlags.ACK, (back.transport as TcpLayer).flags)
    }

    @Test
    fun `后面的包 - 只查不记，负载原样`() {
        val router = router()
        router.handle(tcp(tun4, 50000, remote4, 443, TcpFlags.SYN))
        val data = router.handle(tcp(tun4, 50000, remote4, 443, TcpFlags.ACK or TcpFlags.PSH, payload = "hello"))!!
        assertEquals(listOf(remote4, 50000, tun4, proxyPort), data.ends())
        assertEquals("hello", String(data.transport.payload.toByteArray()))
    }

    @Test
    fun `没有会话的零散包 - 丢掉，不凭空建会话`() {
        val router = router()
        assertEquals(null, router.handle(tcp(tun4, 50000, remote4, 443, TcpFlags.ACK, payload = "x")))
        assertEquals(null, router.handle(tcp(tun4, 50000, remote4, 443, TcpFlags.RST)))
        assertEquals(null, router.handle(tcp(tun4, 50000, remote4, 443, TcpFlags.FIN or TcpFlags.ACK)))
        // 回包方向也一样: 代理的端口发出的、查不到会话的包。
        assertEquals(null, router.handle(tcp(tun4, proxyPort, remote4, 50000, TcpFlags.ACK)))
        assertEquals(NatTable.NOT_FOUND, nat.lookup(remote4.toByteArray(), 50000, 0))
        assertEquals(0, nat.size)
        assertEquals(4L, router.dropped)
        assertEquals(0L, router.rewritten)
    }

    @Test
    fun `同一个源端口发往同一个地址的另一个端口 - 不是这条会话的包，丢掉`() {
        val router = router()
        router.handle(tcp(tun4, 50000, remote4, 443, TcpFlags.SYN))
        assertEquals(null, router.handle(tcp(tun4, 50000, remote4, 80, TcpFlags.ACK, payload = "x")))
        // 原来的会话不受影响。
        assertEquals(443, nat.lookup(remote4.toByteArray(), 50000, 0))
    }

    @Test
    fun `SYN 重传 - 还是同一条会话，照样改写`() {
        val router = router()
        router.handle(tcp(tun4, 50000, remote4, 443, TcpFlags.SYN))
        val again = router.handle(tcp(tun4, 50000, remote4, 443, TcpFlags.SYN), nowMs = 1_000)!!
        assertEquals(listOf(remote4, 50000, tun4, proxyPort), again.ends())
        assertEquals(1, nat.size)
    }

    @Test
    fun `IPv6 - 一样改写；网卡上没配 IPv6 时丢掉`() {
        val router = router()
        val out = router.handle(tcp(tun6, 50000, remote6, 443, TcpFlags.SYN))!!
        assertEquals(listOf(remote6, 50000, tun6, proxyPort), out.ends())
        val back = router.handle(tcp(tun6, proxyPort, remote6, 50000, TcpFlags.SYN or TcpFlags.ACK))!!
        assertEquals(listOf(remote6, 443, tun6, 50000), back.ends())

        val v4Only = router(v6 = false)
        assertEquals(null, v4Only.handle(tcp(tun6, 50001, remote6, 443, TcpFlags.SYN)))
        assertEquals(null, v4Only.handle(udp(tun6, 50001, remote6, 53)))
        assertEquals(2L, v4Only.dropped)
    }

    @Test
    fun `UDP - 交出去，不写回网卡，不进会话表`() {
        val router = router()
        assertEquals(null, router.handle(udp(tun4, 40000, remote4, 53, "query")))
        assertEquals(null, router.handle(udp(tun6, 40001, remote6, 443, "quic!")))
        assertEquals(listOf(Triple(40000, 53, 5), Triple(40001, 443, 5)), udpSeen)
        assertEquals(0, nat.size)
        assertEquals(0L, router.dropped)
        assertEquals(0L, router.rewritten)
    }

    @Test
    fun `源地址不是网卡的地址 - 丢掉`() {
        val router = router()
        val stranger = IpAddress.parse("10.9.9.9")!!
        assertEquals(null, router.handle(tcp(stranger, 50000, remote4, 443, TcpFlags.SYN)))
        assertEquals(null, router.handle(udp(stranger, 50000, remote4, 53)))
        assertEquals(0, nat.size)
        assertTrue(udpSeen.isEmpty())
        assertEquals(2L, router.dropped)
    }

    @Test
    fun `ICMP、分片、截断的、不是 IP 的 - 丢掉，只计数`() {
        val router = router()
        // ICMP 回显请求: IPv4 头里协议号是 1。
        val icmp = tcp(tun4, 50000, remote4, 443, TcpFlags.SYN).also { it[9] = 1 }
        // 分片: "还有分片"位置上。
        val fragment = tcp(tun4, 50000, remote4, 443, TcpFlags.SYN).also { it[6] = 0x20 }
        val whole = tcp(tun4, 50000, remote4, 443, TcpFlags.SYN)
        val truncated = whole.copyOf(whole.size - 5)
        val garbage = ByteArray(40) { 0x7F }
        for (bytes in listOf(icmp, fragment, truncated, garbage, ByteArray(0))) {
            val buf = bytes.copyOf(bytes.size + 64)
            assertEquals(0, router.route(buf, bytes.size, 0))
        }
        assertEquals(5L, router.dropped)
        assertEquals(0, nat.size)
        assertTrue(udpSeen.isEmpty())
    }

    @Test
    fun `会话关了以后 - 收尾的包还能改写；过了保留的时间就丢`() {
        val router = router()
        router.handle(tcp(tun4, 50000, remote4, 443, TcpFlags.SYN))
        router.handle(tcp(tun4, proxyPort, remote4, 50000, TcpFlags.SYN or TcpFlags.ACK))
        assertTrue(nat.close(remote4.toByteArray(), 50000, 443, 1_000))
        // 关套接字引出的 FIN 和对它的确认。
        assertNotNull(router.handle(tcp(tun4, proxyPort, remote4, 50000, TcpFlags.FIN or TcpFlags.ACK), nowMs = 1_001))
        assertNotNull(router.handle(tcp(tun4, 50000, remote4, 443, TcpFlags.ACK), nowMs = 1_002))
        // 保留的时间从最后一个收尾的包算起。
        assertNotNull(router.handle(tcp(tun4, 50000, remote4, 443, TcpFlags.ACK), nowMs = 1_002 + NatTable.DEFAULT_CLOSE_LINGER_MS))
        val late = 1_002 + 2 * NatTable.DEFAULT_CLOSE_LINGER_MS + 1
        assertEquals(null, router.handle(tcp(tun4, 50000, remote4, 443, TcpFlags.ACK), nowMs = late))
    }

    @Test
    fun `包头的各个字段在缓冲里的位置不受上一个包影响`() {
        // 路由器反复用同一个解析结果: 先来一个 IPv6 的，再来一个 IPv4 的。
        val router = router()
        router.handle(tcp(tun6, 50000, remote6, 443, TcpFlags.SYN))
        val out = router.handle(tcp(tun4, 50000, remote4, 80, TcpFlags.SYN))!!
        assertEquals(listOf(remote4, 50000, tun4, proxyPort), out.ends())
        assertEquals(PacketHeader.IPV4_MIN_HEADER + PacketHeader.TCP_MIN_HEADER, out.toBytes().size)
    }
}
