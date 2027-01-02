package io.github.handsomevictor.accessmonitor.capture

import io.github.handsomevictor.accessmonitor.core.net.FlowProtocol
import io.github.handsomevictor.accessmonitor.core.net.HostSource
import io.github.handsomevictor.accessmonitor.core.net.IpAddress
import io.github.handsomevictor.accessmonitor.core.net.Ipv4Layer
import io.github.handsomevictor.accessmonitor.core.net.Octets
import io.github.handsomevictor.accessmonitor.core.net.Packet
import io.github.handsomevictor.accessmonitor.core.net.PacketCodec
import io.github.handsomevictor.accessmonitor.core.net.PacketHeader
import io.github.handsomevictor.accessmonitor.core.net.PacketVerdict
import io.github.handsomevictor.accessmonitor.core.net.UdpLayer
import io.github.handsomevictor.accessmonitor.core.net.VirtualDns
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * UDP 的转发，在回环地址上用真的套接字测。
 *
 * 应用发的包在手机上是从网卡读来的 IP 包；这里直接造一个"从网卡地址发往回环地址上某个端口"的 IP 包交给它，
 * 那个端口上是测试自己开的服务器。回包本来要写回网卡，这里收在一个列表里。
 */
class UdpRelayTest {

    private val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val tun = IpAddress.parse("10.215.173.1")!!
    private val target = IpAddress.of(loopback.address)!!
    private val protector = FakeProtector()
    private val dns = DnsCache()
    private val opened = CopyOnWriteArrayList<LiveFlow>()
    private val recorder = FlowRecorder({ 0 }, { 0 }, dns, tun.toByteArray(), null, { _, _, _, _ -> })
    private val sink = FlowSink { protocol, remote, sourcePort, remotePort, recorded ->
        recorder.opened(protocol, remote, sourcePort, remotePort, recorded).also { opened += it }
    }
    private val written = CopyOnWriteArrayList<Packet>()
    private val writer = TunWriter { packet, length ->
        written += PacketCodec.decode(packet, 0, length)!!
        true
    }
    private val closeables = ArrayList<AutoCloseable>()
    private var now = 0L
    private var relay: UdpRelay? = null

    @After
    fun tearDown() {
        relay?.close()
        for (each in closeables) {
            try {
                each.close()
            } catch (_: Exception) {
                // 已经关了。
            }
        }
    }

    private fun relay(maxFlows: Int = UdpRelay.MAX_FLOWS, dnsPort: Int = UdpRelay.DNS_PORT, redirect: DnsRedirect? = null): UdpRelay =
        UdpRelay(protector, sink, dns, writer, { now }, maxFlows, idleMs = 60_000, dnsIdleMs = 10_000, dnsPort = dnsPort, redirect = redirect).also {
            relay = it
            it.start()
        }

    // 配给 VPN 的虚拟域名服务器地址，和"现在底下那张网的服务器"（测试里随时可以换）。
    private val virtual = IpAddress.parse("10.215.173.2")!!

    @Volatile
    private var upstream: DnsUpstream? = null
    private var upstreamAsked = 0

    /** 域名查询的端口在测试里是 [port]（电脑上绑不了 53）。 */
    private fun redirect(port: Int) = DnsRedirect(VirtualDns(virtual.toByteArray(), null, plainPort = port)) {
        upstreamAsked++
        upstream
    }

    /** 开一个服务器: 收到什么，[answer] 说回什么（null 是不回）。 */
    private fun server(answer: (ByteArray) -> ByteArray? = { it }): DatagramSocket {
        val socket = DatagramSocket(InetSocketAddress(loopback, 0)).also { closeables += it }
        thread(isDaemon = true) {
            val buffer = ByteArray(65_535)
            try {
                while (true) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    val reply = answer(packet.data.copyOf(packet.length)) ?: continue
                    socket.send(DatagramPacket(reply, reply.size, packet.socketAddress))
                }
            } catch (_: IOException) {
                // 测试结束时关掉了。
            }
        }
        return socket
    }

    /** 应用发出一个 UDP 包（从网卡读到的样子）。 */
    private fun UdpRelay.sendFromApp(sourcePort: Int, to: IpAddress, port: Int, payload: ByteArray) {
        val bytes = Packet(Ipv4Layer(tun, to), UdpLayer(sourcePort, port, Octets.of(payload))).toBytes()
        val header = PacketHeader()
        assertEquals(PacketVerdict.OK, header.parse(bytes, 0, bytes.size))
        send(bytes, header, now)
    }

    @Test
    fun `一问一答 - 负载发到远端，回包造成从远端发给应用的包写回网卡，字节数都记上`() {
        val server = server { "re:".toByteArray() + it }
        val relay = relay()
        relay.sendFromApp(40000, target, server.localPort, "hello".toByteArray())
        await("回包写回网卡") { written.size == 1 }
        val back = written.single()
        // R:dp → A:sp。
        assertEquals(target, back.ip.source)
        assertEquals(tun, back.ip.destination)
        assertEquals(server.localPort, back.transport.sourcePort)
        assertEquals(40000, back.transport.destinationPort)
        assertEquals("re:hello", String(back.transport.payload.toByteArray()))
        assertEquals(1, relay.openFlows)
        assertEquals(1, protector.udp)

        // 同一条流再发: 还是那一个套接字，不再登记。
        relay.sendFromApp(40000, target, server.localPort, "again".toByteArray())
        await("第二个回包") { written.size == 2 }
        assertEquals(1, opened.size)
        assertEquals(1, protector.udp)

        relay.close()
        val row = recorder.collect(final = true).single()
        assertEquals(FlowProtocol.UDP, row.protocol)
        assertEquals(server.localPort, row.remotePort)
        assertEquals(10L, row.bytesUp)
        assertEquals(16L, row.bytesDown)
        assertEquals(1L, row.count)
    }

    @Test
    fun `源端口或者目的地不一样 - 各是一条流`() {
        val one = server()
        val two = server()
        val relay = relay()
        relay.sendFromApp(40000, target, one.localPort, byteArrayOf(1))
        relay.sendFromApp(40001, target, one.localPort, byteArrayOf(2))
        relay.sendFromApp(40000, target, two.localPort, byteArrayOf(3))
        await("三个回包") { written.size == 3 }
        assertEquals(3, relay.openFlows)
        assertEquals(
            setOf(Triple(one.localPort, 40000, 1), Triple(one.localPort, 40001, 2), Triple(two.localPort, 40000, 3)),
            written.map { Triple(it.transport.sourcePort, it.transport.destinationPort, it.transport.payload[0]) }.toSet(),
        )
    }

    @Test
    fun `域名查询的应答 - 学到地址对应的域名，记在问的那条流名下；应答照常送回应用`() {
        val response = DnsSamples.message("www.example.com", listOf(DnsSamples.a("www.example.com", 192, 0, 2, 10)))
        val server = server { response }
        val relay = relay(dnsPort = server.localPort)
        val query = DnsSamples.message("www.example.com", emptyList(), response = false)
        relay.sendFromApp(40000, target, server.localPort, query)
        await("应答写回网卡") { written.size == 1 }
        assertArrayEquals(response, written.single().transport.payload.toByteArray())
        val address = IpAddress.parse("192.0.2.10")!!
        assertEquals("www.example.com", dns.nameFor(address, 12345))

        // 问的那条流的归属后来才查到: 之后同一个 UID 的连接优先用它自己查到的。
        dns.put(address, "someone-else.example", UidSource { 10999 })
        assertEquals("someone-else.example", dns.nameFor(address, 10123))
        opened.single().ownerFound(Owner(10123, "com.example.app"))
        assertEquals("www.example.com", dns.nameFor(address, 10123))

        // 之后到那个地址的连接，域名标成推断的。
        val later = recorder.opened(FlowProtocol.TCP, address.toByteArray(), 50000, 443)
        later.ownerFound(Owner(10123, "com.example.app"))
        later.sniffed(io.github.handsomevictor.accessmonitor.core.net.Sniffed.NoHost)
        later.close()
        val row = recorder.collect(final = true).first { it.remotePort == 443 }
        assertEquals("www.example.com", row.host)
        assertEquals(HostSource.DNS, row.hostSource)
    }

    @Test
    fun `不是域名查询端口上的应答 - 不看`() {
        val response = DnsSamples.message("www.example.com", listOf(DnsSamples.a("www.example.com", 192, 0, 2, 10)))
        val server = server { response }
        val relay = relay()
        relay.sendFromApp(40000, target, server.localPort, byteArrayOf(1))
        await("应答写回网卡") { written.size == 1 }
        assertNull(dns.nameFor(IpAddress.parse("192.0.2.10")!!, 1))
        assertEquals(0, dns.size)
    }

    @Test
    fun `太久没有包的流被回收 - 域名查询的流留得短；回收以后再发就重新开一条`() {
        val server = server()
        val dnsServer = server()
        val relay = relay(dnsPort = dnsServer.localPort)
        relay.sendFromApp(40000, target, server.localPort, byteArrayOf(1))
        relay.sendFromApp(40001, target, dnsServer.localPort, byteArrayOf(2))
        await("两个回包") { written.size == 2 }
        assertEquals(0, relay.expire(10_000))
        // 域名查询的那条先到期。
        assertEquals(1, relay.expire(10_001))
        assertEquals(1, relay.openFlows)
        assertTrue(opened.first { it.remotePort == dnsServer.localPort }.closed)
        assertEquals(0, relay.expire(60_000))
        assertEquals(1, relay.expire(60_001))
        assertEquals(0, relay.openFlows)
        assertTrue(opened.all { it.closed })

        // 再发: 新开一条，照常能通。
        now = 70_000
        relay.sendFromApp(40000, target, server.localPort, byteArrayOf(3))
        await("新的回包") { written.size == 3 }
        assertEquals(3, opened.size)
        assertEquals(1, relay.openFlows)
    }

    @Test
    fun `有包来往的流不会被回收 - 收到回包也算活动`() {
        val server = server()
        val relay = relay()
        relay.sendFromApp(40000, target, server.localPort, byteArrayOf(1))
        await("回包") { written.size == 1 }
        // 50 秒的时候又收到一个回包。
        now = 50_000
        relay.sendFromApp(40000, target, server.localPort, byteArrayOf(2))
        await("回包") { written.size == 2 }
        assertEquals(0, relay.expire(100_000))
        assertEquals(1, relay.expire(110_001))
    }

    @Test
    fun `超过上限 - 先回收过期的；还是满就丢新的流的包，不挤掉还在用的`() {
        val server = server()
        val relay = relay(maxFlows = 2)
        relay.sendFromApp(40000, target, server.localPort, byteArrayOf(1))
        relay.sendFromApp(40001, target, server.localPort, byteArrayOf(2))
        await("两个回包") { written.size == 2 }
        relay.sendFromApp(40002, target, server.localPort, byteArrayOf(3))
        assertEquals(2, relay.openFlows)
        assertEquals(1L, relay.dropped)
        assertEquals(2, opened.size)
        // 已有的照常能用。
        relay.sendFromApp(40000, target, server.localPort, byteArrayOf(4))
        await("已有的流的回包") { written.size == 3 }

        // 过了一阵旧的都到期了: 新的流进来时顺手回收，能开。
        now = 61_000
        relay.sendFromApp(40002, target, server.localPort, byteArrayOf(5))
        await("新的流的回包") { written.size == 4 }
        assertEquals(1, relay.openFlows)
        assertEquals(1L, relay.dropped)
    }

    @Test
    fun `protect 失败 - 不往外发，包丢掉，不记`() {
        val server = server()
        protector.allow = false
        val relay = relay()
        relay.sendFromApp(40000, target, server.localPort, byteArrayOf(1))
        assertEquals(1, protector.udp)
        assertEquals(0, relay.openFlows)
        assertEquals(1L, relay.dropped)
        assertTrue(opened.isEmpty())
        Thread.sleep(200)
        assertTrue(written.isEmpty())
    }

    @Test
    fun `多播和广播 - 不转发`() {
        val relay = relay()
        relay.sendFromApp(5353, IpAddress.parse("224.0.0.251")!!, 5353, byteArrayOf(1))
        relay.sendFromApp(1900, IpAddress.parse("239.255.255.250")!!, 1900, byteArrayOf(1))
        relay.sendFromApp(68, IpAddress.parse("255.255.255.255")!!, 67, byteArrayOf(1))
        assertEquals(3L, relay.dropped)
        assertEquals(0, relay.openFlows)
        assertEquals(0, protector.udp)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun `停下 - 所有的流都关掉，之后来的包不处理，可以重复停`() {
        val server = server()
        val relay = relay()
        relay.sendFromApp(40000, target, server.localPort, byteArrayOf(1))
        await("回包") { written.size == 1 }
        relay.close()
        relay.close()
        assertEquals(0, relay.openFlows)
        assertTrue(opened.single().closed)
        relay.sendFromApp(40001, target, server.localPort, byteArrayOf(2))
        assertEquals(1, opened.size)
        // 还没开始跑就停的也不出错。
        UdpRelay(protector, sink, dns, writer, { 0 }).close()
    }

    // ---------------------------------------------------------------- 发给虚拟域名服务器的查询

    @Test
    fun `发给虚拟域名服务器的查询 - 转给现在底下那张网的服务器，应答以虚拟地址的名义写回网卡，记录里是真实的服务器`() {
        val response = DnsSamples.message("www.example.com", listOf(DnsSamples.a("www.example.com", 192, 0, 2, 10)))
        val queries = CopyOnWriteArrayList<ByteArray>()
        val server = server {
            queries += it
            response
        }
        upstream = DnsUpstream(loopback, network = 1)
        val relay = relay(dnsPort = server.localPort, redirect = redirect(server.localPort))
        val query = DnsSamples.message("www.example.com", emptyList(), response = false)
        relay.sendFromApp(40000, virtual, server.localPort, query)
        await("应答写回网卡") { written.size == 1 }

        // 查询原样到了真实的服务器。
        assertArrayEquals(query, queries.single())
        // 应答: 应用看到的是虚拟地址回的（它问的就是虚拟地址）。
        val back = written.single()
        assertEquals(virtual, back.ip.source)
        assertEquals(tun, back.ip.destination)
        assertEquals(server.localPort, back.transport.sourcePort)
        assertEquals(40000, back.transport.destinationPort)
        assertArrayEquals(response, back.transport.payload.toByteArray())
        // 域名照常学到。
        assertEquals("www.example.com", dns.nameFor(IpAddress.parse("192.0.2.10")!!, 12345))

        relay.close()
        // 记录里是实际转发到的服务器，不是虚拟地址。
        val row = recorder.collect(final = true).single()
        assertEquals(FlowProtocol.UDP, row.protocol)
        assertEquals(target, row.remoteAddress)
        assertEquals(server.localPort, row.remotePort)
        assertEquals(query.size.toLong(), row.bytesUp)
        assertEquals(response.size.toLong(), row.bytesDown)
    }

    @Test
    fun `虚拟地址上别的端口 - 丢掉，不往外发，不记，也不去问现在的服务器是谁`() {
        val server = server()
        upstream = DnsUpstream(loopback, network = 1)
        val relay = relay(dnsPort = server.localPort, redirect = redirect(server.localPort))
        val other = if (server.localPort == 40123) 40124 else 40123
        relay.sendFromApp(40000, virtual, other, byteArrayOf(1))
        relay.sendFromApp(40000, virtual, 443, byteArrayOf(1))
        assertEquals(2L, relay.dropped)
        assertEquals(0, relay.openFlows)
        assertEquals(0, protector.udp)
        assertEquals(0, upstreamAsked)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun `现在没有底下的网 - 发给虚拟地址的查询丢掉，不出错；有了网以后照常能通`() {
        val server = server()
        val relay = relay(dnsPort = server.localPort, redirect = redirect(server.localPort))
        upstream = null
        relay.sendFromApp(40000, virtual, server.localPort, byteArrayOf(1))
        relay.sendFromApp(40000, virtual, server.localPort, byteArrayOf(2))
        assertEquals(2L, relay.dropped)
        assertEquals(0, relay.openFlows)
        assertEquals(0, protector.udp)
        assertTrue(opened.isEmpty())

        // 解析服务重发的时候已经有网了。
        upstream = DnsUpstream(loopback, network = 1)
        relay.sendFromApp(40000, virtual, server.localPort, byteArrayOf(3))
        await("应答") { written.size == 1 }
        assertEquals(3, written.single().transport.payload[0])
        assertEquals(virtual, written.single().ip.source)

        // 网又没了: 开着的那条流不能接着用，包丢掉，流关掉。
        upstream = null
        relay.sendFromApp(40000, virtual, server.localPort, byteArrayOf(4))
        assertEquals(3L, relay.dropped)
        assertEquals(0, relay.openFlows)
        assertTrue(opened.single().closed)
        Thread.sleep(200)
        assertEquals(1, written.size)
    }

    @Test
    fun `底下的网换了 - 同一个源端口的下一个查询换一个套接字发，旧的那条流关掉；没换就一直用同一个`() {
        val server = server()
        upstream = DnsUpstream(loopback, network = 1)
        val relay = relay(dnsPort = server.localPort, redirect = redirect(server.localPort))
        relay.sendFromApp(40000, virtual, server.localPort, byteArrayOf(1))
        relay.sendFromApp(40000, virtual, server.localPort, byteArrayOf(2))
        await("两个应答") { written.size == 2 }
        // 同一张网、同一个服务器（换了一个相等的对象也一样）: 还是那一条流。
        upstream = DnsUpstream(loopback, network = 1)
        relay.sendFromApp(40000, virtual, server.localPort, byteArrayOf(3))
        await("第三个应答") { written.size == 3 }
        assertEquals(1, opened.size)
        assertEquals(1, protector.udp)

        // 换了一张网（服务器的地址碰巧一样）: 旧的套接字是连在旧的网上的，不能接着用。
        upstream = DnsUpstream(loopback, network = 2)
        relay.sendFromApp(40000, virtual, server.localPort, byteArrayOf(4))
        await("换网以后的应答") { written.size == 4 }
        assertEquals(2, opened.size)
        assertEquals(2, protector.udp)
        assertTrue(opened[0].closed)
        assertEquals(1, relay.openFlows)
        assertEquals(0L, relay.dropped)
        assertEquals(listOf(1, 2, 3, 4), written.map { it.transport.payload[0] })
        assertTrue(written.all { it.ip.source == virtual && it.transport.destinationPort == 40000 })
    }

    @Test
    fun `底下那张网的服务器是 IPv6 的 - 应用用 IPv4 问虚拟地址，照样转得过去，记录里是那个 IPv6 地址`() {
        val loopback6 = InetAddress.getByAddress(ByteArray(16).also { it[15] = 1 })
        val socket = try {
            DatagramSocket(InetSocketAddress(loopback6, 0))
        } catch (_: IOException) {
            null
        }
        assumeTrue("这台电脑上没有 IPv6 的回环地址", socket != null)
        closeables += socket!!
        thread(isDaemon = true) {
            val buffer = ByteArray(1500)
            try {
                while (true) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    socket.send(DatagramPacket(packet.data, packet.length, packet.socketAddress))
                }
            } catch (_: IOException) {
                // 测试结束时关掉了。
            }
        }
        upstream = DnsUpstream(loopback6, network = 1)
        val relay = relay(dnsPort = socket.localPort, redirect = redirect(socket.localPort))
        relay.sendFromApp(40000, virtual, socket.localPort, "v6".toByteArray())
        await("应答") { written.size == 1 }
        // 写回网卡的还是一个 IPv4 的包，从虚拟地址来。
        assertEquals(virtual, written.single().ip.source)
        assertEquals(tun, written.single().ip.destination)
        assertEquals("v6", String(written.single().transport.payload.toByteArray()))
        relay.close()
        assertEquals("::1", recorder.collect(final = true).single().remoteAddress.toString())
    }

    @Test
    fun `不是发给虚拟地址的 - 和没有虚拟地址时一样，域名查询也照原来的地址发`() {
        val response = DnsSamples.message("www.example.com", listOf(DnsSamples.a("www.example.com", 192, 0, 2, 10)))
        val server = server { response }
        // 现在没有底下的网也不影响: 根本不去问。
        upstream = null
        val relay = relay(dnsPort = server.localPort, redirect = redirect(server.localPort))
        relay.sendFromApp(40000, target, server.localPort, DnsSamples.message("www.example.com", emptyList(), response = false))
        await("应答") { written.size == 1 }
        assertEquals(target, written.single().ip.source)
        assertEquals(0, upstreamAsked)
        assertEquals("www.example.com", dns.nameFor(IpAddress.parse("192.0.2.10")!!, 1))
        relay.close()
        assertEquals(target, recorder.collect(final = true).single().remoteAddress)
    }
}
