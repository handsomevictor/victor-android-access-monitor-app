package io.github.handsomevictor.accessmonitor.probe

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import io.github.handsomevictor.accessmonitor.core.net.DnsParser
import io.github.handsomevictor.accessmonitor.core.net.InternetChecksum
import io.github.handsomevictor.accessmonitor.core.net.IpAddress
import io.github.handsomevictor.accessmonitor.core.net.NatRewriter
import io.github.handsomevictor.accessmonitor.core.net.NatTable
import io.github.handsomevictor.accessmonitor.core.net.PacketCodec
import io.github.handsomevictor.accessmonitor.core.net.PacketHeader
import io.github.handsomevictor.accessmonitor.core.net.PacketVerdict
import io.github.handsomevictor.accessmonitor.core.net.Sniffed
import io.github.handsomevictor.accessmonitor.core.net.TcpFlags
import io.github.handsomevictor.accessmonitor.core.net.TlsSniSniffer
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * VPN 探针的转发部分: 验证 docs/DATA_SOURCES.md "抓包"一节的转发方式在目标系统上走不走得通。
 *
 * 记号同 NatRewriter: A 是虚拟网卡的地址，R 是 App 要连的远端，sp 是 App 的源端口，dp 是远端端口，P 是本机代理的端口。
 *
 * - TCP: 从虚拟网卡读到 `A:sp → R:dp`，记进 NatTable，改写成 `R:sp → A:P` 写回虚拟网卡，内核把它交给本机代理。
 *   代理的回包 `A:P → R:sp` 再从虚拟网卡读出来，改写成 `R:dp → A:sp` 写回去。
 * - 代理: 远端是文档示例网段里的假地址时，自己当回显服务器，不往外连。
 *   其他远端: 开一条先 protect() 过的连接连过去，两个方向转发字节，App 发出的头几段喂给 TlsSniSniffer。
 *   [refuseDotTo] 里的服务器的 853 端口（加密 DNS）: 接受以后马上复位，不往外连。
 * - UDP: 假地址的直接造一个回包写回虚拟网卡。其他的每条流一个 protect() 过的 DatagramSocket 转发。
 *   目的端口 53 的另外用 DnsParser 解析。
 * - 其余的包（ICMP、分片、认不出的）只计数，丢掉。
 *
 * 解析、改写、校验和、会话表、DNS、SNI 用的都是 :core 里正式的类，这样探针走的就是正式代码要走的路。
 *
 * 只记计数、端口、标志位、UID、用时和布尔值。包里的内容不记；地址只记我们自己的测试目标
 * （[recordServerAddresses] 为 true 时多记一个 DNS 服务器的地址），其他地址只记属于哪一类。
 */
internal class VpnForwarder(
    private val tun: ParcelFileDescriptor,
    private val tunV4: ByteArray,
    private val tunV6: ByteArray,
    private val testHost: String,
    private val recordServerAddresses: Boolean,
    private val refuseDotTo: List<ByteArray>,
    private val protectTcp: (Socket) -> Boolean,
    private val protectUdp: (DatagramSocket) -> Boolean,
    private val connectionOwnerUid: (protocol: Int, local: InetSocketAddress, remote: InetSocketAddress) -> Int,
    private val uidClass: (Int) -> String,
) {

    /** 现在在做哪一步（"hold"、"T1"……）。新出现的流和 DNS 包记下当时的这个值，结果里按它分开。 */
    @Volatile
    var phase: String = "setup"

    // 不指定地址的监听在这个系统上同时接受 IPv4 和 IPv6。
    private val server = ServerSocket(0, PROXY_BACKLOG)
    val proxyPort: Int = server.localPort

    private val nat = NatTable()
    private val stopped = AtomicBoolean(false)
    private val counters = ConcurrentHashMap<String, AtomicLong>()
    private val tcpFlows = ConcurrentHashMap<FlowKey, TcpFlow>()
    private val udpRelays = ConcurrentHashMap<UdpKey, UdpRelay>()
    private val dnsSeen = CopyOnWriteArrayList<DnsSeen>()
    private val open = ConcurrentHashMap.newKeySet<Closeable>()
    private val pool: ExecutorService = Executors.newCachedThreadPool()
    private val tunOut = FileOutputStream(tun.fileDescriptor)
    private val writeLock = Any()
    private val startedAt = SystemClock.elapsedRealtime()
    private val ownerLookups = AtomicInteger()
    private val ownerLookupMicros = AtomicLong()
    private val ownerLookupMaxMicros = AtomicLong()

    @Volatile
    private var lastTunWriteError = ""

    // 叫醒读虚拟网卡的线程用的管道。关掉一个文件描述符叫不醒正卡在 read 里的线程，
    // 所以读之前先用 poll 同时等"有包"和"该停了"。
    private val wake: Array<FileDescriptor> = Os.pipe()
    private val reader = Thread({ readLoop() }, "vpn-probe-tun")
    private val acceptor = Thread({ acceptLoop() }, "vpn-probe-accept")

    // 只给读虚拟网卡的线程用的缓冲。
    private val scratchV4 = ByteArray(IpAddress.IPV4_LENGTH)
    private val scratchV6 = ByteArray(IpAddress.IPV6_LENGTH)
    private val udpOut = ByteArray(MAX_PACKET)

    fun start() {
        reader.start()
        acceptor.start()
    }

    /** 停下并关掉虚拟网卡（VPN 随之断开）。可以重复调。 */
    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        try {
            Os.write(wake[1], byteArrayOf(1), 0, 1)
        } catch (e: ErrnoException) {
            count("wakeWriteFailed")
        } catch (e: IOException) {
            count("wakeWriteFailed")
        }
        closeQuietly(server)
        for (closeable in open) closeQuietly(closeable)
        pool.shutdownNow()
        try {
            reader.join(READER_JOIN_MS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        closeQuietly(tun)
        for (fd in wake) {
            try {
                Os.close(fd)
            } catch (e: ErrnoException) {
                count("wakeCloseFailed")
            }
        }
    }

    // ---------------------------------------------------------------- 读虚拟网卡

    private fun readLoop() {
        val buf = ByteArray(MAX_PACKET)
        val header = PacketHeader()
        val input = FileInputStream(tun.fileDescriptor)
        val tunPoll = StructPollfd().apply {
            fd = tun.fileDescriptor
            events = OsConstants.POLLIN.toShort()
        }
        val wakePoll = StructPollfd().apply {
            fd = wake[0]
            events = OsConstants.POLLIN.toShort()
        }
        val fds = arrayOf(tunPoll, wakePoll)
        while (!stopped.get()) {
            try {
                Os.poll(fds, -1)
            } catch (e: ErrnoException) {
                count("tunPollFailed")
                break
            }
            if (stopped.get() || wakePoll.revents.toInt() != 0) break
            if (tunPoll.revents.toInt() and OsConstants.POLLIN == 0) {
                // 没有可读的包却被叫醒: 网卡出错或者被关了。
                count("tunPollWithoutData")
                break
            }
            val length = try {
                input.read(buf)
            } catch (e: IOException) {
                count("tunReadFailed")
                break
            }
            if (length < 0) break
            if (length > 0) handlePacket(buf, length, header)
        }
    }

    private fun handlePacket(buf: ByteArray, length: Int, header: PacketHeader) {
        count("tunPacketsRead")
        val verdict = header.parse(buf, 0, length)
        if (verdict != PacketVerdict.OK) {
            val known = verdict == PacketVerdict.UNSUPPORTED || verdict == PacketVerdict.FRAGMENT
            count("dropped.${verdict.name}" + if (known) ".protocol${header.protocol}" else "")
            return
        }
        // 只计数，不因此丢包: 改写用的是增量更新，原来错的校验和改完还是错的，由收包的一端去丢。
        if (!InternetChecksum.transportValid(buf, header)) count(if (header.isTcp) "tcpChecksumInvalidOnRead" else "udpChecksumInvalidOnRead")
        if (!header.isIpv6 && !InternetChecksum.ipv4HeaderValid(buf, header)) count("ipv4HeaderChecksumInvalidOnRead")
        val tunAddress = if (header.isIpv6) tunV6 else tunV4
        if (!sameBytes(buf, header.sourceAddressOffset, tunAddress)) {
            count("dropped.sourceNotTunAddress")
            return
        }
        if (header.isTcp) handleTcp(buf, header) else handleUdp(buf, header)
    }

    private fun handleTcp(buf: ByteArray, header: PacketHeader) {
        val now = SystemClock.elapsedRealtime()
        if (header.sourcePort == proxyPort) {
            // 代理的回包 A:P → R:sp。
            count("tcpFromProxySeen")
            val flow = tcpFlows[FlowKey.of(buf, header.destinationAddressOffset, header.addressLength, header.destinationPort)]
            val remotePort = nat.lookupInbound(buf, header, now)
            if (remotePort == NatTable.NOT_FOUND) {
                count("dropped.tcpFromProxyWithoutSession")
                return
            }
            if (flow != null) {
                val synAck = TcpFlags.SYN or TcpFlags.ACK
                if (header.tcpFlags and synAck == synAck) flow.synAckOnTun.incrementAndGet()
                if (flow.proxyClosed) flow.packetsAfterProxyClose.incrementAndGet()
            }
            if (!NatRewriter.inbound(buf, header, remotePort)) {
                count("dropped.rewriteFailed")
                return
            }
            if (writeTun(buf, header.totalLength)) {
                count("tcpInboundRewritten")
                flow?.inboundRewritten?.incrementAndGet()
            }
            return
        }

        // App 发出的包 A:sp → R:dp。
        val key = FlowKey.of(buf, header.destinationAddressOffset, header.addressLength, header.sourcePort)
        var flow = tcpFlows[key]
        if (header.isTcpOpening) {
            count("tcpSynSeen")
            when (nat.recordOutbound(buf, header, now)) {
                NatTable.Recorded.NEW -> {
                    flow = newTcpFlow(buf, header, now)
                    tcpFlows[key] = flow
                }
                NatTable.Recorded.REFRESHED -> if (flow == null) {
                    flow = newTcpFlow(buf, header, now)
                    tcpFlows[key] = flow
                }
                NatTable.Recorded.CONFLICT -> {
                    count("dropped.natConflict")
                    return
                }
                NatTable.Recorded.FULL -> {
                    count("dropped.natFull")
                    return
                }
                null -> {
                    count("dropped.natRejected")
                    return
                }
            }
            flow.synSeen.incrementAndGet()
        } else {
            // 不是开头的包: 必须已经有同一个 dp 的会话。NatTable 没有"按出方向的包查"的入口，所以先把 R 拷出来。
            val remote = if (header.isIpv6) scratchV6 else scratchV4
            buf.copyInto(remote, 0, header.destinationAddressOffset, header.destinationAddressOffset + header.addressLength)
            if (nat.lookup(remote, header.sourcePort, now, refresh = true) != header.destinationPort) {
                count("dropped.tcpWithoutSession")
                return
            }
            if (flow != null && flow.proxyClosed) flow.packetsAfterProxyClose.incrementAndGet()
        }
        if (!NatRewriter.outbound(buf, header, proxyPort)) {
            count("dropped.rewriteFailed")
            return
        }
        if (writeTun(buf, header.totalLength)) {
            count("tcpOutboundRewritten")
            flow?.outboundRewritten?.incrementAndGet()
        }
    }

    private fun newTcpFlow(buf: ByteArray, header: PacketHeader, now: Long): TcpFlow {
        val remote = buf.copyOfRange(header.destinationAddressOffset, header.destinationAddressOffset + header.addressLength)
        return TcpFlow(
            ipv6 = header.isIpv6,
            sourcePort = header.sourcePort,
            remote = remote,
            remotePort = header.destinationPort,
            phase = phase,
            firstSeenMs = now - startedAt,
            // 归属要用改写之前的地址查，所以在这里查，不等到代理接受连接。
            ownerUid = lookupOwner(OsConstants.IPPROTO_TCP, buf, header),
        )
    }

    private fun handleUdp(buf: ByteArray, header: PacketHeader) {
        count("udpPacketsSeen")
        val remote = buf.copyOfRange(header.destinationAddressOffset, header.destinationAddressOffset + header.addressLength)
        val remoteClass = addressClass(remote)
        var dns: DnsSeen? = null
        if (header.destinationPort == DNS_PORT) dns = noteDnsQuery(buf, header, remote, remoteClass)

        if (remoteClass == CLASS_FAKE) {
            // 假地址: 探针自己回显。回包是 R:dp → A:sp，直接造一个 UDP 包写回虚拟网卡。
            val written = PacketCodec.writeUdp(
                out = udpOut,
                outOffset = 0,
                source = remote,
                sourceOffset = 0,
                destination = buf,
                destinationOffset = header.sourceAddressOffset,
                addressLength = header.addressLength,
                sourcePort = header.destinationPort,
                destinationPort = header.sourcePort,
                payload = buf,
                payloadOffset = header.payloadOffset,
                payloadLength = header.payloadLength,
            )
            if (written > 0 && writeTun(udpOut, written)) count("udpEchoed") else count("udpEchoFailed")
            return
        }
        if (remoteClass == CLASS_MULTICAST || remoteClass == CLASS_BROADCAST) {
            count("dropped.udpMulticastOrBroadcast")
            return
        }

        val key = UdpKey(FlowKey.of(remote, 0, remote.size, header.sourcePort), header.destinationPort)
        var relay = udpRelays[key]
        if (relay == null) {
            if (udpRelays.size >= MAX_UDP_RELAYS) {
                count("dropped.udpTooManyFlows")
                return
            }
            relay = openUdpRelay(key, buf, header, remote) ?: return
            udpRelays[key] = relay
            try {
                pool.execute(relay)
            } catch (e: RejectedExecutionException) {
                udpRelays.remove(key)
                closeQuietly(relay.socket)
                return
            }
        }
        if (dns != null) relay.dns.add(dns)
        try {
            relay.socket.send(DatagramPacket(buf, header.payloadOffset, header.payloadLength))
            count("udpRelayedOut")
        } catch (e: IOException) {
            count("udpRelaySendFailed.${errorName(e)}")
        }
    }

    private fun openUdpRelay(key: UdpKey, buf: ByteArray, header: PacketHeader, remote: ByteArray): UdpRelay? {
        val socket = try {
            DatagramSocket()
        } catch (e: IOException) {
            count("udpRelayOpenFailed.${errorName(e)}")
            return null
        }
        // 没有 protect() 成功就不能往外发: 发出去的包会再进虚拟网卡，转成死循环。
        if (!protectUdp(socket)) {
            count("udpProtectFailed")
            socket.close()
            return null
        }
        try {
            socket.soTimeout = UDP_IDLE_MS
            socket.connect(InetSocketAddress(InetAddress.getByAddress(remote), header.destinationPort))
        } catch (e: IOException) {
            count("udpRelayConnectFailed.${errorName(e)}")
            socket.close()
            return null
        }
        open.add(socket)
        count("udpRelaysOpened")
        val client = buf.copyOfRange(header.sourceAddressOffset, header.sourceAddressOffset + header.addressLength)
        return UdpRelay(key, client, header.sourcePort, remote, header.destinationPort, socket)
    }

    private fun noteDnsQuery(buf: ByteArray, header: PacketHeader, remote: ByteArray, remoteClass: String): DnsSeen {
        count("dnsUdpQueriesSeen")
        val message = DnsParser.parse(buf, header.payloadOffset, header.payloadLength)
        val question = message?.questions?.firstOrNull()
        val seen = DnsSeen(
            ipv6 = header.isIpv6,
            phase = phase,
            serverClass = remoteClass,
            server = if (recordServerAddresses) IpAddress.of(remote)?.toString() else null,
            ownerUid = lookupOwner(OsConstants.IPPROTO_UDP, buf, header),
            parsed = message != null,
            messageId = message?.id ?: -1,
            questionType = question?.type ?: -1,
            questionIsTestName = question != null && question.name.trimEnd('.').equals(testHost, ignoreCase = true),
        )
        if (dnsSeen.size < MAX_DNS_REPORTED) dnsSeen.add(seen) else count("dnsQueriesNotListed")
        return seen
    }

    /** 这条连接属于哪个 UID。用的是改写之前的地址: 本机 A:sp，远端 R:dp。 */
    private fun lookupOwner(protocol: Int, buf: ByteArray, header: PacketHeader): String {
        val size = header.addressLength
        val began = System.nanoTime()
        val answer = try {
            val local = InetSocketAddress(
                InetAddress.getByAddress(buf.copyOfRange(header.sourceAddressOffset, header.sourceAddressOffset + size)),
                header.sourcePort,
            )
            val remote = InetSocketAddress(
                InetAddress.getByAddress(buf.copyOfRange(header.destinationAddressOffset, header.destinationAddressOffset + size)),
                header.destinationPort,
            )
            uidClass(connectionOwnerUid(protocol, local, remote))
        } catch (e: RuntimeException) {
            "error:${e.javaClass.simpleName}"
        } catch (e: IOException) {
            "error:${e.javaClass.simpleName}"
        }
        val micros = (System.nanoTime() - began) / 1000
        ownerLookups.incrementAndGet()
        ownerLookupMicros.addAndGet(micros)
        if (micros > ownerLookupMaxMicros.get()) ownerLookupMaxMicros.set(micros)
        return answer
    }

    private fun writeTun(buf: ByteArray, length: Int): Boolean {
        try {
            synchronized(writeLock) { tunOut.write(buf, 0, length) }
            return true
        } catch (e: IOException) {
            count("tunWriteFailed")
            lastTunWriteError = errorName(e)
            return false
        }
    }

    // ---------------------------------------------------------------- 本机代理

    private fun acceptLoop() {
        while (!stopped.get()) {
            val socket = try {
                server.accept()
            } catch (e: IOException) {
                break
            }
            count("proxyAccepts")
            open.add(socket)
            try {
                pool.execute { serve(socket) }
            } catch (e: RejectedExecutionException) {
                closeQuietly(socket)
            }
        }
    }

    private fun serve(socket: Socket) {
        var flow: TcpFlow? = null
        try {
            // 改写以后，连接的对端就是 R:sp，正好是会话表的键。
            val peer = socket.remoteSocketAddress as? InetSocketAddress ?: return
            val remote = peer.address.address
            val remotePort = nat.lookup(remote, peer.port, SystemClock.elapsedRealtime())
            flow = tcpFlows[FlowKey.of(remote, 0, remote.size, peer.port)]
            if (remotePort == NatTable.NOT_FOUND || flow == null) {
                // 不是从虚拟网卡绕过来的连接（比如别的设备直接连了这个端口）: 不认，关掉。
                count("proxyAcceptWithoutSession")
                return
            }
            count("natLookupHit")
            flow.accepted = true
            flow.natLookupHit = true
            if (addressClass(remote) == CLASS_FAKE) {
                flow.role = "echo"
                echo(socket, flow)
            } else if (remotePort == DOT_PORT && refuseDotTo.any { it.contentEquals(remote) }) {
                // 关闭前把 linger 设成 0，对方收到的是复位（RST）而不是正常结束，马上知道这条路不通。
                flow.role = "refused-dot"
                count("dotRefused")
                socket.setSoLinger(true, 0)
            } else {
                flow.role = "relay"
                relay(socket, flow, remote, remotePort)
            }
        } catch (e: IOException) {
            flow?.proxyError = errorName(e)
        } finally {
            closeQuietly(socket)
            open.remove(socket)
            // 这里不删会话表里的这一条: 关闭以后，双方的 FIN 和 ACK 还要经过虚拟网卡改写。
            // 关了之后又经过了多少个包，记在 packetsAfterProxyClose 里。
            flow?.proxyClosed = true
        }
    }

    private fun echo(socket: Socket, flow: TcpFlow) {
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        val buf = ByteArray(STREAM_BUFFER)
        while (!stopped.get()) {
            val n = input.read(buf)
            if (n < 0) break
            output.write(buf, 0, n)
            flow.bytesEchoed.addAndGet(n.toLong())
        }
    }

    private fun relay(socket: Socket, flow: TcpFlow, remote: ByteArray, remotePort: Int) {
        val upstream = Socket()
        open.add(upstream)
        try {
            // 先绑定，系统才真的建出这个套接字，protect() 才有东西可以标记。
            upstream.bind(null)
            val protectedOk = protectTcp(upstream)
            flow.protectOk = if (protectedOk) "true" else "false"
            if (!protectedOk) {
                // 没有 protect() 成功就不能往外连: 这条连接会再进虚拟网卡，再绕回代理，转成死循环。
                count("tcpProtectFailed")
                return
            }
            try {
                upstream.connect(InetSocketAddress(InetAddress.getByAddress(remote), remotePort), UPSTREAM_CONNECT_MS)
            } catch (e: IOException) {
                flow.upstream = "failed:${errorName(e)}"
                count("upstreamConnectFailed")
                return
            }
            flow.upstream = "connected"
            count("upstreamConnected")
            val down = pool.submit {
                try {
                    pump(upstream.getInputStream(), socket.getOutputStream(), flow.bytesDown, null, flow)
                    socket.shutdownOutput()
                } catch (e: IOException) {
                    flow.proxyError = errorName(e)
                }
            }
            try {
                pump(socket.getInputStream(), upstream.getOutputStream(), flow.bytesUp, TlsSniSniffer(), flow)
                upstream.shutdownOutput()
            } catch (e: IOException) {
                flow.proxyError = errorName(e)
            }
            try {
                down.get()
            } catch (e: Exception) {
                flow.proxyError = errorName(e)
            }
        } finally {
            closeQuietly(upstream)
            open.remove(upstream)
        }
    }

    /** 把一个方向的字节搬过去。[sniffer] 只是旁观: 先喂给它，照常转发，不等它的结论。 */
    private fun pump(input: InputStream, output: OutputStream, counter: AtomicLong, sniffer: TlsSniSniffer?, flow: TcpFlow) {
        val buf = ByteArray(STREAM_BUFFER)
        while (!stopped.get()) {
            val n = input.read(buf)
            if (n < 0) break
            if (sniffer != null && sniffer.result === Sniffed.NeedMore) flow.sni = sniText(sniffer.feed(buf, 0, n))
            output.write(buf, 0, n)
            counter.addAndGet(n.toLong())
        }
    }

    private fun sniText(result: Sniffed): String = when (result) {
        // 域名只在它是我们自己的测试目标时才写出来。
        is Sniffed.Found -> if (result.host.equals(testHost, ignoreCase = true)) "found:$testHost" else "found:other"
        Sniffed.NeedMore -> "need-more"
        Sniffed.NotMatched -> "not-tls"
        Sniffed.NoHost -> "tls-without-sni"
        Sniffed.TooLong -> "too-long"
    }

    // ---------------------------------------------------------------- UDP 转发

    private inner class UdpRelay(
        val key: UdpKey,
        val client: ByteArray,
        val clientPort: Int,
        val remote: ByteArray,
        val remotePort: Int,
        val socket: DatagramSocket,
    ) : Runnable {
        val dns = CopyOnWriteArrayList<DnsSeen>()

        override fun run() {
            val inBuf = ByteArray(MAX_PACKET)
            val out = ByteArray(MAX_PACKET)
            val packet = DatagramPacket(inBuf, inBuf.size)
            try {
                while (!stopped.get()) {
                    packet.setData(inBuf, 0, inBuf.size)
                    socket.receive(packet)
                    count("udpRelayedBack")
                    if (remotePort == DNS_PORT) noteDnsResponse(inBuf, packet.length)
                    // 回包 R:dp → A:sp，现造一个 IP 包写回虚拟网卡。
                    val written = PacketCodec.writeUdp(out, 0, remote, 0, client, 0, remote.size, remotePort, clientPort, inBuf, 0, packet.length)
                    if (written <= 0 || !writeTun(out, written)) count("udpReplyWriteFailed")
                }
            } catch (e: IOException) {
                // 一段时间没有回包（超时），或者探针停了、套接字被关: 这条流结束。
            } finally {
                udpRelays.remove(key)
                open.remove(socket)
                socket.close()
            }
        }

        private fun noteDnsResponse(buf: ByteArray, length: Int) {
            count("dnsUdpResponsesSeen")
            val message = DnsParser.parse(buf, 0, length)
            if (message == null || !message.isResponse) {
                count("dnsUdpResponsesNotParsed")
                return
            }
            for (seen in dns) {
                if (seen.messageId == message.id) {
                    seen.answered = true
                    seen.answerRecords = message.answers.size
                }
            }
        }
    }

    // ---------------------------------------------------------------- 结果

    /** 一次连接测试结束后，按本机端口找它在虚拟网卡上留下的记录。 */
    fun tcpFlow(remote: ByteArray, sourcePort: Int): JSONObject? = tcpFlows[FlowKey.of(remote, 0, remote.size, sourcePort)]?.toJson()

    /** TCP 流的记录。[onlyPhase] 不是 null 时只要那一步里出现的。最多 [MAX_FLOWS_REPORTED] 条。 */
    fun tcpFlowsJson(onlyPhase: String? = null): JSONArray {
        val out = JSONArray()
        tcpFlows.values.asSequence()
            .filter { onlyPhase == null || it.phase == onlyPhase }
            .sortedBy { it.firstSeenMs }
            .take(MAX_FLOWS_REPORTED)
            .forEach { out.put(it.toJson()) }
        return out
    }

    fun tcpFlowCount(onlyPhase: String? = null, remotePort: Int? = null): Int =
        tcpFlows.values.count { (onlyPhase == null || it.phase == onlyPhase) && (remotePort == null || it.remotePort == remotePort) }

    /** 这一步里出现的 TCP 流里，有没有哪一条满足 [predicate]。 */
    fun anyTcpFlow(onlyPhase: String, remotePort: Int, predicate: (accepted: Boolean, upstream: String) -> Boolean): Boolean =
        tcpFlows.values.any { it.phase == onlyPhase && it.remotePort == remotePort && predicate(it.accepted, it.upstream) }

    fun dnsJson(onlyPhase: String? = null): JSONArray {
        val out = JSONArray()
        for (seen in dnsSeen) {
            if (onlyPhase == null || seen.phase == onlyPhase) out.put(seen.toJson())
        }
        return out
    }

    fun countersJson(): JSONObject {
        val out = JSONObject()
        for (name in counters.keys.sorted()) out.put(name, counters[name]?.get() ?: 0)
        val lookups = ownerLookups.get()
        out.put(
            "ownerUidLookup",
            JSONObject()
                .put("calls", lookups)
                .put("averageMicros", if (lookups == 0) 0 else ownerLookupMicros.get() / lookups)
                .put("maxMicros", ownerLookupMaxMicros.get()),
        )
        out.put("tcpFlows", tcpFlows.size)
        out.put("natTableSize", nat.size)
        if (lastTunWriteError.isNotEmpty()) out.put("lastTunWriteError", lastTunWriteError)
        return out
    }

    private fun count(name: String) {
        counters.getOrPut(name) { AtomicLong() }.incrementAndGet()
    }

    private fun closeQuietly(closeable: Closeable) {
        try {
            closeable.close()
        } catch (e: IOException) {
            count("closeFailed")
        }
    }

    private fun TcpFlow.toJson(): JSONObject {
        val json = JSONObject()
            .put("ipv6", ipv6)
            .put("phase", phase)
            .put("firstSeenMillis", firstSeenMs)
            .put("sourcePort", sourcePort)
            .put("remotePort", remotePort)
            .put("remoteClass", addressClass(remote))
            .put("ownerUid", ownerUid)
            .put("synOnTun", synSeen.get())
            .put("outboundRewritten", outboundRewritten.get())
            .put("proxyAccepted", accepted)
            .put("natLookupHit", natLookupHit)
            .put("synAckOnTun", synAckOnTun.get())
            .put("inboundRewritten", inboundRewritten.get())
            .put("role", role)
            .put("packetsAfterProxyClose", packetsAfterProxyClose.get())
        // 地址只写我们自己的假目标。
        if (addressClass(remote) == CLASS_FAKE) json.put("remote", IpAddress.of(remote)?.toString())
        if (role == "echo") json.put("bytesEchoed", bytesEchoed.get())
        if (role == "relay") {
            json.put("protect", protectOk)
                .put("upstream", upstream)
                .put("bytesUp", bytesUp.get())
                .put("bytesDown", bytesDown.get())
                .put("sni", sni)
        }
        if (proxyError.isNotEmpty()) json.put("proxyError", proxyError)
        return json
    }

    private fun DnsSeen.toJson(): JSONObject {
        val json = JSONObject()
            .put("ipv6", ipv6)
            .put("phase", phase)
            .put("serverClass", serverClass)
            .put("ownerUid", ownerUid)
            .put("parsed", parsed)
            .put("questionType", questionType)
            .put("questionIsTestName", questionIsTestName)
            .put("answered", answered)
            .put("answerRecords", answerRecords)
        if (server != null) json.put("server", server)
        return json
    }

    companion object {
        const val CLASS_FAKE = "fake-test-target"
        const val CLASS_MULTICAST = "multicast"
        const val CLASS_BROADCAST = "broadcast"
        const val DNS_PORT = 53
        const val DOT_PORT = 853

        /** 一个 IP 包最长 65535 字节。 */
        private const val MAX_PACKET = 65535
        private const val STREAM_BUFFER = 16 * 1024
        private const val PROXY_BACKLOG = 64
        private const val UPSTREAM_CONNECT_MS = 5_000
        private const val UDP_IDLE_MS = 10_000
        private const val MAX_UDP_RELAYS = 64
        private const val MAX_FLOWS_REPORTED = 60
        private const val MAX_DNS_REPORTED = 40
        private const val READER_JOIN_MS = 1_000L

        /**
         * 地址属于哪一类。假目标是文档示例网段（IPv4 的 198.51.100.0/24，IPv6 的 2001:db8::/32）:
         * 公网上没有这些地址，探针自己应答。
         */
        fun addressClass(address: ByteArray): String {
            val b0 = address[0].toInt() and 0xFF
            val b1 = address[1].toInt() and 0xFF
            if (address.size == IpAddress.IPV4_LENGTH) {
                val b2 = address[2].toInt() and 0xFF
                return when {
                    b0 == 198 && b1 == 51 && b2 == 100 -> CLASS_FAKE
                    b0 == 10 || (b0 == 172 && b1 in 16..31) || (b0 == 192 && b1 == 168) -> "private"
                    b0 == 169 && b1 == 254 -> "link-local"
                    b0 == 127 -> "loopback"
                    b0 == 255 -> CLASS_BROADCAST
                    b0 in 224..239 -> CLASS_MULTICAST
                    else -> "public"
                }
            }
            val b2 = address[2].toInt() and 0xFF
            val b3 = address[3].toInt() and 0xFF
            return when {
                b0 == 0x20 && b1 == 0x01 && b2 == 0x0d && b3 == 0xb8 -> CLASS_FAKE
                b0 == 0xFF -> CLASS_MULTICAST
                b0 and 0xFE == 0xFC -> "private"
                // fe80::/10 是链路本地；fec0::/10 是旧的站点本地，算私有。
                b0 == 0xFE && b1 and 0xC0 == 0x80 -> "link-local"
                b0 == 0xFE && b1 and 0xC0 == 0xC0 -> "private"
                else -> "public"
            }
        }

        /** 异常的类名；能找到系统错误码时带上它的名字。不带异常的文字: 那里面可能有地址。 */
        fun errorName(e: Throwable): String {
            var cause: Throwable? = e
            while (cause != null) {
                if (cause is ErrnoException) return "${e.javaClass.simpleName}(${OsConstants.errnoName(cause.errno)})"
                cause = cause.cause
            }
            return e.javaClass.simpleName
        }

        private fun sameBytes(buf: ByteArray, at: Int, expected: ByteArray): Boolean {
            for (i in expected.indices) {
                if (buf[at + i] != expected[i]) return false
            }
            return true
        }
    }
}

/** 一条 TCP 流在会话表里的键: 协议族、App 的源端口 sp、远端地址 R（按两个 64 位数存）。 */
internal data class FlowKey(val ipv6: Boolean, val port: Int, val high: Long, val low: Long) {
    companion object {
        fun of(address: ByteArray, at: Int, size: Int, port: Int): FlowKey {
            val ipv6 = size == IpAddress.IPV6_LENGTH
            return FlowKey(
                ipv6 = ipv6,
                port = port,
                high = if (ipv6) bits(address, at, 8) else 0L,
                low = if (ipv6) bits(address, at + 8, 8) else bits(address, at, 4),
            )
        }

        private fun bits(address: ByteArray, at: Int, count: Int): Long {
            var value = 0L
            for (i in 0 until count) value = (value shl 8) or (address[at + i].toLong() and 0xFF)
            return value
        }
    }
}

/** 一条 UDP 流的键: 和 TCP 一样，再加上远端端口（UDP 不经过本机代理，同一个 sp 可以发往不同的端口）。 */
internal data class UdpKey(val flow: FlowKey, val remotePort: Int)

/** 一条 TCP 流在虚拟网卡和代理两边看到的情况。 */
internal class TcpFlow(
    val ipv6: Boolean,
    val sourcePort: Int,
    val remote: ByteArray,
    val remotePort: Int,
    val phase: String,
    val firstSeenMs: Long,
    val ownerUid: String,
) {
    val synSeen = AtomicInteger()
    val outboundRewritten = AtomicInteger()
    val synAckOnTun = AtomicInteger()
    val inboundRewritten = AtomicInteger()
    val packetsAfterProxyClose = AtomicInteger()
    val bytesEchoed = AtomicLong()
    val bytesUp = AtomicLong()
    val bytesDown = AtomicLong()

    @Volatile var accepted = false

    @Volatile var natLookupHit = false

    @Volatile var role = "none"

    @Volatile var protectOk = "not-attempted"

    @Volatile var upstream = "not-attempted"

    @Volatile var sni = "no-data"

    @Volatile var proxyError = ""

    @Volatile var proxyClosed = false
}

/** 虚拟网卡上看到的一个发往 53 端口的 UDP 包。 */
internal class DnsSeen(
    val ipv6: Boolean,
    val phase: String,
    val serverClass: String,
    val server: String?,
    val ownerUid: String,
    val parsed: Boolean,
    val messageId: Int,
    val questionType: Int,
    val questionIsTestName: Boolean,
) {
    @Volatile var answered = false

    @Volatile var answerRecords = 0
}
