package io.github.handsomevictor.accessmonitor.capture

import io.github.handsomevictor.accessmonitor.core.net.FlowProtocol
import io.github.handsomevictor.accessmonitor.core.net.HostSource
import io.github.handsomevictor.accessmonitor.core.net.NatTable
import io.github.handsomevictor.accessmonitor.core.net.Sniffed
import io.github.handsomevictor.accessmonitor.core.net.VirtualDns
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * 本机的 TCP 代理，在回环地址上用真的套接字测。
 *
 * 在手机上，应用的连接是被改写以后绕到代理来的，代理看到的对端是"远端的地址 + 应用的源端口"。
 * 这里没有网卡和改写: 测试自己从回环地址连代理，所以"远端的地址"就是回环地址，
 * 会话表里记的远端端口指向测试自己开的一个服务器。代理的逻辑走的是同一条路。
 *
 * 代理在这里只听回环地址（正式用的时候听所有地址）: 有的系统允许"听所有地址"的端口和别的程序"只听回环地址"的端口
 * 是同一个号，这时连回环地址会连到别的程序那里去，测试就时好时坏。
 */
class TcpProxyTest {

    private val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val nat = NatTable()
    private val protector = FakeProtector()
    private val opened = CopyOnWriteArrayList<LiveFlow>()
    private val recorder = FlowRecorder({ 0 }, { 0 }, DnsCache(), byteArrayOf(10, 0, 0, 2), null, { _, _, _, _ -> })
    private val sink = FlowSink { protocol, remote, sourcePort, remotePort, recorded ->
        recorder.opened(protocol, remote, sourcePort, remotePort, recorded).also { opened += it }
    }
    private val closeables = ArrayList<AutoCloseable>()
    private val resetWhileConnecting = HashSet<Socket>()
    private var proxy: TcpProxy? = null

    @After
    fun tearDown() {
        proxy?.close()
        for (each in closeables) {
            try {
                each.close()
            } catch (_: Exception) {
                // 已经关了。
            }
        }
    }

    private fun proxy(
        sessions: ProxySessions = NatSessions(nat),
        maxConnections: Int = TcpProxy.MAX_CONNECTIONS,
        redirect: DnsRedirect? = null,
        conditions: SocketConditions? = null,
    ): TcpProxy {
        val made = if (conditions == null) {
            TcpProxy(sessions, protector, sink, { 0 }, maxConnections, bindAddress = loopback, redirect = redirect)
        } else {
            TcpProxy(sessions, protector, sink, { 0 }, maxConnections, bindAddress = loopback, redirect = redirect, conditions = conditions)
        }
        proxy = made
        made.start()
        return made
    }

    /** 开一个服务器，每条接进来的连接交给 [serve]。 */
    private fun server(address: InetAddress = loopback, serve: (Socket) -> Unit): ServerSocket {
        val server = ServerSocket(0, 50, address).also { closeables += it }
        thread(isDaemon = true) {
            try {
                while (true) {
                    val socket = server.accept()
                    thread(isDaemon = true) { socket.use(serve) }
                }
            } catch (_: IOException) {
                // 测试结束时关掉了。
            }
        }
        return server
    }

    /** 原样送回的服务器: 对方说完了，它也说完。 */
    private fun echoServer(address: InetAddress = loopback): ServerSocket = server(address) { socket ->
        val buffer = ByteArray(8192)
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        var count = input.read(buffer)
        while (count >= 0) {
            output.write(buffer, 0, count)
            count = input.read(buffer)
        }
        socket.shutdownOutput()
    }

    /** 像应用那样连代理: 先在会话表里记一条"这个源端口要去 [remotePort]"，再连。 */
    private fun connect(proxy: TcpProxy, remotePort: Int?, sessions: NatTable = nat): Socket {
        val socket = Socket().also { closeables += it }
        socket.bind(InetSocketAddress(loopback, 0))
        if (remotePort != null) sessions.record(loopback.address, socket.localPort, remotePort, 0)
        socket.soTimeout = 5_000
        try {
            socket.connect(InetSocketAddress(loopback, proxy.port), 5_000)
        } catch (_: SocketException) {
            // 代理复位得很快的时候，有的系统在 connect() 里就把复位报出来了。对测试来说和"连上以后马上被复位"是一回事。
            resetWhileConnecting += socket
        }
        return socket
    }

    /** 读到对方结束为止。被复位时抛 [IOException]。 */
    private fun Socket.readAll(): ByteArray = getInputStream().readBytes()

    /**
     * 等这条连接断开，中间没有收到任何数据: 被复位，或者对方结束。
     * 收到了数据、或者等了很久还开着，都算失败（消息里写明是哪一种，和两头的端口）。
     */
    private fun Socket.assertEndedWithoutData() {
        if (this in resetWhileConnecting) return
        val outcome = try {
            val read = getInputStream().read()
            if (read < 0) null else "收到了数据（第一个字节是 $read）"
        } catch (_: SocketTimeoutException) {
            "等了 $soTimeout 毫秒还开着"
        } catch (_: IOException) {
            null
        }
        if (outcome != null) fail("连接应该断开，但是$outcome。本机端口 $localPort，对端端口 $port")
    }

    @Test
    fun `正常的一条连接 - 两个方向的字节原样搬过去，数对了个数，正常结束`() {
        val server = echoServer()
        val proxy = proxy()
        val client = connect(proxy, server.localPort)
        val sent = ByteArray(200_000) { (it * 31).toByte() }
        // 一边发一边收: 服务器是原样送回的，只发不收的话两头的缓冲都会塞满。
        val received = arrayOfNulls<ByteArray>(1)
        val reader = thread { received[0] = client.readAll() }
        client.getOutputStream().write(sent)
        client.shutdownOutput()
        reader.join(10_000)
        assertArrayEquals(sent, received[0])

        await("连接收尾") { proxy.openConnections == 0 }
        val flow = opened.single()
        assertTrue(flow.closed)
        assertEquals(1, protector.tcp)
        // 会话标成了关闭中，没有删: 收尾的包还查得到。
        assertEquals(server.localPort, nat.lookup(loopback.address, client.localPort, 0))
        val row = recorder.collect(final = true).single()
        assertEquals(FlowProtocol.TCP, row.protocol)
        assertEquals(server.localPort, row.remotePort)
        assertEquals(200_000L, row.bytesUp)
        assertEquals(200_000L, row.bytesDown)
        assertEquals(1L, row.count)
        assertEquals(0L, proxy.rejected)
    }

    @Test
    fun `应用发出的第一段里的域名 - 看得出来，转发不受影响`() {
        val server = echoServer()
        val proxy = proxy()
        val client = connect(proxy, server.localPort)
        val request = "GET / HTTP/1.1\r\nHost: Example.COM\r\nAccept: */*\r\n\r\n".toByteArray()
        client.getOutputStream().write(request)
        client.shutdownOutput()
        assertArrayEquals(request, client.readAll())
        await("连接收尾") { proxy.openConnections == 0 }
        assertEquals(Sniffed.Found("example.com", HostSource.HTTP_HOST), opened.single().sniffed)
    }

    @Test
    fun `半关闭 - 应用说完以后服务器还能接着发`() {
        val gotAll = CountDownLatch(1)
        val server = server { socket ->
            // 读到应用说完，才开始回答。
            val request = socket.getInputStream().readBytes()
            gotAll.countDown()
            socket.getOutputStream().write("got ${request.size}".toByteArray())
            socket.shutdownOutput()
        }
        val proxy = proxy()
        val client = connect(proxy, server.localPort)
        client.getOutputStream().write(ByteArray(1234))
        client.shutdownOutput()
        assertTrue(gotAll.await(5, TimeUnit.SECONDS))
        assertEquals("got 1234", String(client.readAll()))
    }

    @Test
    fun `往外连不通 - 应用那一头被复位，会话关掉，这一次照样记下来`() {
        // 开了又关的端口: 现在没有人听。
        val dead = ServerSocket(0, 1, loopback).let { it.localPort.also { _ -> it.close() } }
        val proxy = proxy()
        val client = connect(proxy, dead)
        client.assertEndedWithoutData()
        await("连接收尾") { proxy.openConnections == 0 && opened.size == 1 && opened.single().closed }
        val row = recorder.collect(final = true).single()
        assertEquals(dead, row.remotePort)
        assertEquals(1L, row.count)
        assertEquals(0L, row.bytesUp)
    }

    @Test
    fun `protect 失败 - 不往外连，应用那一头被复位`() {
        val reached = CountDownLatch(1)
        val server = server { reached.countDown() }
        protector.allow = false
        val proxy = proxy()
        val client = connect(proxy, server.localPort)
        client.assertEndedWithoutData()
        await("连接收尾") { proxy.openConnections == 0 && opened.size == 1 }
        assertEquals(1, protector.tcp)
        // 服务器那边没有人来连过。
        assertFalse(reached.await(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun `查不到会话的连接 - 马上复位，不往外连，不记`() {
        val proxy = proxy()
        val client = connect(proxy, remotePort = null)
        client.assertEndedWithoutData()
        await("拒绝计数") { proxy.rejected == 1L }
        assertEquals(0, protector.tcp)
        assertTrue(opened.isEmpty())
        assertEquals(0, proxy.openConnections)
    }

    @Test
    fun `超过上限的连接 - 马上复位并关掉它的会话，已有的不受影响`() {
        val server = echoServer()
        val proxy = proxy(maxConnections = 2)
        val first = connect(proxy, server.localPort)
        val second = connect(proxy, server.localPort)
        await("两条都接上") { proxy.openConnections == 2 }
        val third = connect(proxy, server.localPort)
        third.assertEndedWithoutData()
        await("拒绝计数") { proxy.rejected == 1L }
        assertEquals(2, proxy.openConnections)
        assertEquals(2, opened.size)
        // 已有的照常能用。
        for (socket in listOf(first, second)) {
            socket.getOutputStream().write("ping".toByteArray())
            socket.shutdownOutput()
            assertEquals("ping", String(socket.readAll()))
        }
    }

    @Test
    fun `服务器那一头中途断了 - 应用那一头也断`() {
        val server = server { socket ->
            socket.getInputStream().read()
            // 复位，不是正常结束。
            socket.setSoLinger(true, 0)
        }
        val proxy = proxy()
        val client = connect(proxy, server.localPort)
        client.getOutputStream().write(1)
        client.assertEndedWithoutData()
        await("连接收尾") { proxy.openConnections == 0 }
    }

    @Test
    fun `停下 - 所有的连接都断开，会话都关掉，可以重复停`() {
        val server = echoServer()
        val proxy = proxy()
        val clients = List(3) { connect(proxy, server.localPort) }
        await("都接上") { proxy.openConnections == 3 }
        proxy.close()
        proxy.close()
        for (client in clients) client.assertEndedWithoutData()
        assertEquals(0, proxy.openConnections)
        assertTrue(opened.all { it.closed })
        // 还没开始跑就停的也不出错。
        TcpProxy(NatSessions(nat), protector, sink, { 0 }, bindAddress = loopback).close()
    }

    // ---------------------------------------------------------------- 不在等事件的那一头

    /**
     * 测试里的"问系统这个套接字的状况": 按对端的端口给答案，记下问过谁。
     * 应用那一头的对端端口是应用自己的端口，往外那一头的对端端口是服务器的端口。没有指定的按 [fallback] 答。
     */
    private class FakeConditions(private val fallback: SocketCondition) : SocketConditions {
        val verdicts = ConcurrentHashMap<Int, SocketCondition>()
        val asked = CopyOnWriteArrayList<Int>()

        override fun of(channel: SocketChannel): SocketCondition {
            val port = (channel.remoteAddress as InetSocketAddress).port
            asked += port
            return verdicts[port] ?: fallback
        }
    }

    /** 读到对方说完以后不回答也不关，等 [release] 再回 [reply]。 */
    private fun holdingServer(gotAll: CountDownLatch, release: CountDownLatch, reply: ByteArray = ByteArray(0)): ServerSocket =
        server { socket ->
            socket.drain()
            gotAll.countDown()
            release.await(20, TimeUnit.SECONDS)
            socket.getOutputStream().write(reply)
            socket.shutdownOutput()
        }

    /** 一连上就发 [payload]，然后说完，再等对方说完。 */
    private fun sendingServer(payload: ByteArray): ServerSocket = server { socket ->
        socket.getOutputStream().write(payload)
        socket.shutdownOutput()
        socket.drain()
    }

    /** 读到对方说完，读到的不要。 */
    private fun Socket.drain() {
        val input = getInputStream()
        val scratch = ByteArray(4096)
        var count = input.read(scratch)
        while (count >= 0) count = input.read(scratch)
    }

    /** 等往应用去的方向堵住: 应用不读，代理那边记的下行字节数不再涨。 */
    private fun awaitStalled(flow: () -> LiveFlow?, total: Int) {
        var last = -1L
        await("往应用去的方向堵住") {
            val now = flow()?.bytesDown ?: 0L
            val stalled = now > 0 && now == last
            last = now
            Thread.sleep(200)
            stalled
        }
        assertTrue("数据没有堵住，这个场景没有测到东西（已经过去 $last 字节）", last < total)
    }

    @Test
    fun `应用半关以后出了错而上游不关 - 查一遍就把这条连接收掉，这一次照样记下来`() {
        val gotAll = CountDownLatch(1)
        val release = CountDownLatch(1)
        val server = holdingServer(gotAll, release)
        val conditions = FakeConditions(SocketCondition.OPEN)
        val proxy = proxy(conditions = conditions)
        val client = connect(proxy, server.localPort)
        client.getOutputStream().write(ByteArray(100))
        client.shutdownOutput()
        assertTrue(gotAll.await(5, TimeUnit.SECONDS))
        assertEquals(1, proxy.openConnections)

        conditions.verdicts[client.localPort] = SocketCondition.BROKEN
        proxy.sweep()
        await("连接收尾") { proxy.openConnections == 0 && opened.single().closed }
        client.assertEndedWithoutData()
        val row = recorder.collect(final = true).single()
        assertEquals(100L, row.bytesUp)
        assertEquals(0L, row.bytesDown)
        assertEquals(1L, row.count)
        release.countDown()
    }

    @Test
    fun `查一遍时半关的连接好着 - 不动它，服务器接着回完`() {
        val gotAll = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reply = ByteArray(50_000) { (it * 7).toByte() }
        val server = holdingServer(gotAll, release, reply)
        val conditions = FakeConditions(SocketCondition.OPEN)
        val proxy = proxy(conditions = conditions)
        val client = connect(proxy, server.localPort)
        client.getOutputStream().write(ByteArray(100))
        client.shutdownOutput()
        assertTrue(gotAll.await(5, TimeUnit.SECONDS))

        proxy.sweep()
        // 应用那一头读到头了，什么事件都不等: 查的就是它。
        await("查过应用那一头") { client.localPort in conditions.asked }
        assertEquals(1, proxy.openConnections)
        release.countDown()
        assertArrayEquals(reply, client.readAll())
        await("连接收尾") { proxy.openConnections == 0 }
        val row = recorder.collect(final = true).single()
        assertEquals(100L, row.bytesUp)
        assertEquals(50_000L, row.bytesDown)
    }

    @Test
    fun `问不到状况的那一头从选择器上拿下来 - 半关的连接照常回完，正常结束`() {
        val gotAll = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reply = ByteArray(300_000) { (it * 13).toByte() }
        val server = holdingServer(gotAll, release, reply)
        val conditions = FakeConditions(SocketCondition.UNKNOWN)
        val proxy = proxy(conditions = conditions)
        val client = connect(proxy, server.localPort)
        client.getOutputStream().write(ByteArray(100))
        client.shutdownOutput()
        assertTrue(gotAll.await(5, TimeUnit.SECONDS))

        proxy.sweep()
        await("查过应用那一头") { client.localPort in conditions.asked }
        // 再查一遍: 已经拿下来的那一头还是问不到，不出错。
        proxy.sweep()
        await("又查了一遍") { conditions.asked.count { it == client.localPort } >= 2 }
        assertEquals(1, proxy.openConnections)
        release.countDown()
        assertArrayEquals(reply, client.readAll())
        await("连接收尾") { proxy.openConnections == 0 }
        assertTrue(opened.single().closed)
        val row = recorder.collect(final = true).single()
        assertEquals(100L, row.bytesUp)
        assertEquals(300_000L, row.bytesDown)
    }

    @Test
    fun `暂停读的那一头被拿下来 - 另一头写完了重新登记，数据一个字节不少`() {
        val payload = ByteArray(STALL_BYTES) { (it * 31).toByte() }
        val server = sendingServer(payload)
        val conditions = FakeConditions(SocketCondition.UNKNOWN)
        val proxy = proxy(conditions = conditions)
        val client = connect(proxy, server.localPort)
        // 应用不读: 往应用去的方向堵住，代理暂停从服务器那一头读。
        awaitStalled({ opened.firstOrNull() }, payload.size)

        proxy.sweep()
        await("查过往外的那一头") { server.localPort in conditions.asked }
        client.soTimeout = 20_000
        val received = client.readAll()
        assertEquals(payload.size, received.size)
        assertArrayEquals(payload, received)
        client.shutdownOutput()
        await("连接收尾") { proxy.openConnections == 0 }
        assertEquals(payload.size.toLong(), recorder.collect(final = true).single().bytesDown)
    }

    @Test
    fun `两个方向都结束的那一头 - 不再问，它之后出错不连累另一头没送完的数据`() {
        val payload = ByteArray(STALL_BYTES) { (it * 17).toByte() }
        val server = sendingServer(payload)
        val conditions = FakeConditions(SocketCondition.OPEN)
        val proxy = proxy(conditions = conditions)
        val client = connect(proxy, server.localPort)
        // 应用先说完，但是不读: 服务器发的数据和它的"说完了"堵在代理这里。
        client.shutdownOutput()
        awaitStalled({ opened.firstOrNull() }, payload.size)

        conditions.verdicts[server.localPort] = SocketCondition.FINISHED
        proxy.sweep()
        await("查过往外的那一头") { server.localPort in conditions.asked }
        // 之后这一头"出了错": 不该再问它，更不该因此把连接复位。
        conditions.verdicts[server.localPort] = SocketCondition.BROKEN
        // 另开一条半关的连接当记号: 它被查到，说明改了答案以后确实又查过一遍。
        val gotAll = CountDownLatch(1)
        val release = CountDownLatch(1)
        val other = connect(proxy, holdingServer(gotAll, release).localPort)
        other.shutdownOutput()
        assertTrue(gotAll.await(5, TimeUnit.SECONDS))
        proxy.sweep()
        await("改了答案以后又查了一遍") { other.localPort in conditions.asked }
        assertEquals(1, conditions.asked.count { it == server.localPort })

        client.soTimeout = 20_000
        assertArrayEquals(payload, client.readAll())
        release.countDown()
        await("连接收尾") { proxy.openConnections == 0 }
    }

    @Test
    fun `连着白醒 - 查出了原因就重新数，连着查不出来够多次才报`() {
        val guard = EmptySelectGuard(limit = 3)
        assertFalse(guard.fruitless(acted = false))
        assertFalse(guard.fruitless(acted = false))
        // 查出了原因: 重新数。
        assertFalse(guard.fruitless(acted = true))
        assertFalse(guard.fruitless(acted = false))
        // 中间正常地选中过键: 也重新数。
        guard.reset()
        assertFalse(guard.fruitless(acted = false))
        assertFalse(guard.fruitless(acted = false))
        assertTrue(guard.fruitless(acted = false))
        // 报过以后重新数。
        assertFalse(guard.fruitless(acted = false))
    }

    // ---------------------------------------------------------------- 发给虚拟域名服务器的连接

    // 现在底下那张网的域名服务器（测试里随时可以换），和被问了几次。
    @Volatile
    private var upstream: DnsUpstream? = null
    private val upstreamAsked = AtomicInteger()

    /**
     * 测试里应用那一头是从回环地址连过来的，代理看到的"应用要连的地址"就是回环地址:
     * 默认把它当成配给 VPN 的虚拟域名服务器地址。两个端口在测试里换成服务器实际听的端口。
     */
    private fun redirect(plainPort: Int, tlsPort: Int, virtual: ByteArray = loopback.address) =
        DnsRedirect(VirtualDns(virtual, null, plainPort, tlsPort)) {
            upstreamAsked.incrementAndGet()
            upstream
        }

    /** 一个肯定不是 [taken] 的端口号。 */
    private fun portOtherThan(taken: Int): Int = if (taken == 9) 10 else 9

    @Test
    fun `发给虚拟域名服务器的连接 - 连到现在底下那张网的服务器，端口不变，地址族可以不一样；记录里是真实的服务器`() {
        val loopback6 = InetAddress.getByAddress(ByteArray(16).also { it[15] = 1 })
        val available = try {
            ServerSocket(0, 1, loopback6).close()
            true
        } catch (_: IOException) {
            false
        }
        assumeTrue("这台电脑上没有 IPv6 的回环地址", available)
        // 真实的服务器只在 IPv6 的回环地址上听: 代理要是照应用连的地址（IPv4 的回环地址）往外连，是连不上的。
        val server = echoServer(loopback6)
        upstream = DnsUpstream(loopback6, network = 1)
        // 服务器听的端口当成加密查询的端口: 这个端口也照样转给真实的服务器。
        val proxy = proxy(redirect = redirect(plainPort = portOtherThan(server.localPort), tlsPort = server.localPort))
        val client = connect(proxy, server.localPort)
        client.getOutputStream().write("hello".toByteArray())
        client.shutdownOutput()
        assertEquals("hello", String(client.readAll()))
        await("连接收尾") { proxy.openConnections == 0 }

        assertEquals(1, upstreamAsked.get())
        assertEquals(1, protector.tcp)
        assertEquals(0L, proxy.rejected)
        val row = recorder.collect(final = true).single()
        assertEquals("::1", row.remoteAddress.toString())
        assertEquals(server.localPort, row.remotePort)
        assertEquals(5L, row.bytesUp)
        assertEquals(5L, row.bytesDown)
        // 会话是按应用连的那个地址记的，关的也是它: 标成了关闭中（还查得到，过了保留的时间就没了）。
        assertEquals(server.localPort, nat.lookup(loopback.address, client.localPort, 0))
        assertEquals(NatTable.NOT_FOUND, nat.lookup(loopback.address, client.localPort, NatTable.DEFAULT_CLOSE_LINGER_MS + 1))
    }

    @Test
    fun `虚拟地址上别的端口 - 马上复位并关掉会话，不往外连，不记，也不去问现在的服务器是谁`() {
        val reached = CountDownLatch(1)
        val server = server { reached.countDown() }
        upstream = DnsUpstream(loopback, network = 1)
        val dnsPort = portOtherThan(server.localPort)
        val proxy = proxy(redirect = redirect(plainPort = dnsPort, tlsPort = dnsPort))
        val client = connect(proxy, server.localPort)
        client.assertEndedWithoutData()
        await("拒绝计数") { proxy.rejected == 1L }
        assertEquals(0, proxy.openConnections)
        assertEquals(0, protector.tcp)
        assertEquals(0, upstreamAsked.get())
        assertTrue(opened.isEmpty())
        assertFalse(reached.await(300, TimeUnit.MILLISECONDS))
        assertEquals(NatTable.NOT_FOUND, nat.lookup(loopback.address, client.localPort, NatTable.DEFAULT_CLOSE_LINGER_MS + 1))
    }

    @Test
    fun `现在没有底下的网 - 发给虚拟域名服务器的连接马上复位并关掉会话，不往外连，不记`() {
        val reached = CountDownLatch(1)
        val server = server { reached.countDown() }
        upstream = null
        val proxy = proxy(redirect = redirect(plainPort = server.localPort, tlsPort = server.localPort))
        val client = connect(proxy, server.localPort)
        client.assertEndedWithoutData()
        await("拒绝计数") { proxy.rejected == 1L }
        assertEquals(1, upstreamAsked.get())
        assertEquals(0, proxy.openConnections)
        assertEquals(0, protector.tcp)
        assertTrue(opened.isEmpty())
        assertFalse(reached.await(300, TimeUnit.MILLISECONDS))
        assertEquals(NatTable.NOT_FOUND, nat.lookup(loopback.address, client.localPort, NatTable.DEFAULT_CLOSE_LINGER_MS + 1))
    }

    @Test
    fun `不是发给虚拟地址的连接 - 和没有虚拟地址时一样，域名查询的端口也照应用连的地址往外连`() {
        val server = echoServer()
        // 现在没有底下的网也不影响: 根本不去问。
        upstream = null
        val virtual = byteArrayOf(10, 215.toByte(), 173.toByte(), 2)
        val proxy = proxy(redirect = redirect(plainPort = server.localPort, tlsPort = server.localPort, virtual = virtual))
        val client = connect(proxy, server.localPort)
        client.getOutputStream().write("plain".toByteArray())
        client.shutdownOutput()
        assertEquals("plain", String(client.readAll()))
        await("连接收尾") { proxy.openConnections == 0 }
        assertEquals(0, upstreamAsked.get())
        assertEquals("127.0.0.1", recorder.collect(final = true).single().remoteAddress.toString())
    }

    // ---------------------------------------------------------------- 关闭的顺序

    /**
     * 包在正式的会话表外面: 记下每一次关会话，以及那一刻代理往外连的那个套接字关了没有；
     * 还可以把代理卡在"关会话"这一步上。
     */
    private class WatchedSessions(private val real: ProxySessions, private val upstreamClosed: () -> Boolean?) : ProxySessions {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closes = CopyOnWriteArrayList<Triple<Int, Int, Boolean>>()

        /** 每次关会话的那一刻，往外连的套接字是不是已经关了。 */
        val socketClosedFirst = CopyOnWriteArrayList<Boolean?>()

        override fun lookup(remote: ByteArray, sourcePort: Int, nowMs: Long): Int = real.lookup(remote, sourcePort, nowMs)

        override fun close(remote: ByteArray, sourcePort: Int, remotePort: Int, nowMs: Long): Boolean {
            socketClosedFirst += upstreamClosed()
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
            return real.close(remote, sourcePort, remotePort, nowMs).also { closes += Triple(sourcePort, remotePort, it) }
        }
    }

    private fun watched(gated: Boolean): WatchedSessions =
        WatchedSessions(NatSessions(nat)) { protector.lastTcp?.isClosed }.also { if (!gated) it.release.countDown() }

    @Test
    fun `先关会话、再关套接字 - 正常结束的连接`() {
        // 代理关一条连接的时候，先把会话标成关闭中。那一刻它自己的套接字必须还没关:
        // 套接字一关，应用就可以用同一个源端口再连，那时会话表里看到的必须已经是"关闭中"。
        val server = echoServer()
        val sessions = watched(gated = false)
        val proxy = proxy(sessions)
        val client = connect(proxy, server.localPort)
        client.getOutputStream().write("bye".toByteArray())
        client.shutdownOutput()
        assertEquals("bye", String(client.readAll()))
        await("连接收尾") { proxy.openConnections == 0 && sessions.closes.size == 1 }
        assertEquals(listOf<Boolean?>(false), sessions.socketClosedFirst.toList())
        // 关会话时带着这条连接自己的远端端口。
        assertEquals(listOf(Triple(client.localPort, server.localPort, true)), sessions.closes.toList())
        // 关完以后套接字确实关了。
        await("套接字关掉") { protector.lastTcp?.isClosed == true }
    }

    @Test
    fun `先关会话、再关套接字 - 出错的连接`() {
        // 服务器那一头复位: 代理要把两头都复位。顺序一样。
        val server = server { socket ->
            socket.getInputStream().read()
            socket.setSoLinger(true, 0)
        }
        val sessions = watched(gated = false)
        val proxy = proxy(sessions)
        val client = connect(proxy, server.localPort)
        client.getOutputStream().write(1)
        client.assertEndedWithoutData()
        await("连接收尾") { proxy.openConnections == 0 && sessions.closes.size == 1 }
        assertEquals(listOf<Boolean?>(false), sessions.socketClosedFirst.toList())
    }

    @Test
    fun `先关会话、再关套接字 - 停下代理时关掉的连接`() {
        val server = echoServer()
        val sessions = watched(gated = false)
        val proxy = proxy(sessions)
        connect(proxy, server.localPort)
        await("接上") { proxy.openConnections == 1 }
        proxy.close()
        assertEquals(listOf<Boolean?>(false), sessions.socketClosedFirst.toList())
        assertEquals(1, sessions.closes.size)
    }

    @Test
    fun `关会话带着远端端口 - 会话已经换成别的连接时不会关错`() {
        // 这条连接要关的时候，同一个源端口的会话已经换成了另一条连接的（去另一个端口）。
        val dead = ServerSocket(0, 1, loopback).let { it.localPort.also { _ -> it.close() } }
        val sessions = watched(gated = true)
        val proxy = proxy(sessions)
        val client = connect(proxy, dead)
        assertTrue(sessions.entered.await(5, TimeUnit.SECONDS))
        val other = if (dead == 9) 10 else 9
        assertTrue(nat.remove(loopback.address, client.localPort))
        assertEquals(NatTable.Recorded.NEW, nat.record(loopback.address, client.localPort, other, 0))
        sessions.release.countDown()
        await("连接收尾") { proxy.openConnections == 0 && sessions.closes.size == 1 }
        // 没关成，新的会话还是开着的: 过了"关闭中"保留的时间它还在。
        assertEquals(listOf(Triple(client.localPort, dead, false)), sessions.closes.toList())
        assertEquals(other, nat.lookup(loopback.address, client.localPort, NatTable.DEFAULT_CLOSE_LINGER_MS + 1))
    }

    private companion object {
        /** 足够把回环地址上两头的系统缓冲都塞满的量。 */
        const val STALL_BYTES = 16 * 1024 * 1024
    }
}
