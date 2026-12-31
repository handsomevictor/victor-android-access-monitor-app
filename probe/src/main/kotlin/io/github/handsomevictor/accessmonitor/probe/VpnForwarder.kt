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
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * VPN 探针的转发部分: 验证 docs/DATA_SOURCES.md "抓包"一节的转发方式在目标系统上走不走得通。
 *
 * 记号同 NatRewriter: A 是虚拟网卡的地址，R 是 App 要连的远端，sp 是 App 的源端口，dp 是远端端口，P 是本机代理的端口。
 *
 * - TCP: 从虚拟网卡读到 `A:sp → R:dp`，改写成 `R:sp → A:P` 写回虚拟网卡，内核把它交给本机代理。
 *   代理的回包 `A:P → R:sp` 再从虚拟网卡读出来，改写成 `R:dp → A:sp` 写回去。
 * - 会话表（NatTable）: 只有连接的第一个包（SYN 置位、ACK 没有）会记一条；同一条连接后面的出方向的包只查不记，
 *   查不到就丢掉并计数。代理做完一条连接时把它的会话标成"关闭中"，不删: 收尾的包还要查表改写。
 *   关闭之后又改写了多少个包、有多少个包因为查不到会话被丢掉，都按方向记下来。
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
    private val sessionCounters = ConcurrentHashMap<String, AtomicLong>()

    // 每个键上现在的那条流。同一个键上换了一条连接时，这里跟着会话表换成新的。
    private val tcpFlows = ConcurrentHashMap<FlowKey, TcpFlow>()

    // 出现过的每一条流，包括被同一个键上的新连接换下去的。结果从这里出，不然被换下去的那条就看不到了。
    private val tcpFlowLog = ConcurrentLinkedQueue<TcpFlow>()
    private val synSeen = CopyOnWriteArrayList<SynSeen>()
    private val notFoundSeen = CopyOnWriteArrayList<JSONObject>()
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

    @Volatile
    private var settleWaiter: SettleWaiter? = null

    // 叫醒读虚拟网卡的线程用的管道。关掉一个文件描述符叫不醒正卡在 read 里的线程，
    // 所以读之前先用 poll 同时等"有包"和"该停了"。
    private val wake: Array<FileDescriptor> = Os.pipe()
    private val reader = Thread({ readLoop() }, "vpn-probe-tun")
    private val acceptor = Thread({ acceptLoop() }, "vpn-probe-accept")

    // 只给读虚拟网卡的线程用的缓冲。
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
                noteNotFound("inbound", flow, flow?.remotePort ?: -1, buf, header, now)
                flow?.trace(now, "dropped <", header, outbound = false)
                return
            }
            if (flow != null) {
                val synAck = TcpFlags.SYN or TcpFlags.ACK
                if (header.tcpFlags and synAck == synAck) flow.synAckOnTun.incrementAndGet()
                flow.trace(now, "<", header, outbound = false)
            }
            // 入方向分不出是这个键上的哪一条连接（代理那一头是同一组地址和端口），所以按键上现在的那条流算。
            val afterClose = flow != null && flow.sessionClosed
            if (!NatRewriter.inbound(buf, header, remotePort)) {
                count("dropped.rewriteFailed")
                return
            }
            if (writeTun(buf, header.totalLength)) {
                count("tcpInboundRewritten")
                flow?.inboundRewritten?.incrementAndGet()
                if (flow != null && afterClose) {
                    countSession("inboundRewrittenAfterClose")
                    flow.inboundAfterClose.incrementAndGet()
                }
            }
            return
        }

        // App 发出的包 A:sp → R:dp。
        val key = FlowKey.of(buf, header.destinationAddressOffset, header.addressLength, header.sourcePort)
        var flow = tcpFlows[key]
        var afterClose = false
        if (header.isTcpOpening) {
            count("tcpSynSeen")
            // 记之前先看探针自己知道的: 这个键上原来有没有流、关了没有、是不是同一个 dp。和会话表给的结果对照着看。
            val previous = previousOnKey(flow, header.destinationPort)
            // 只有这个线程往表里记，所以前后两次的条数可以比: 记了新的而条数没变，就是顶掉了原来的一条。
            // （表满时会先回收过期的，条数会变少；探针里的连接数远到不了表的容量。）
            val sizeBefore = nat.size
            val recorded = nat.recordOutbound(buf, header, now)
            val replaced = recorded == NatTable.Recorded.NEW && nat.size == sizeBefore
            val result = recorded?.name ?: "REJECTED"
            noteSyn(header, result, previous, replaced)
            when (recorded) {
                NatTable.Recorded.NEW -> {
                    flow = newTcpFlow(buf, header, now, result, previous, replaced)
                    tcpFlows[key] = flow
                    tcpFlowLog.add(flow)
                }
                // 关闭中的会话被同一个 dp 的新连接重新打开: 那是另一条连接，另记一条流。没关的是 SYN 重传，还是原来那条。
                NatTable.Recorded.REFRESHED -> if (flow == null || flow.sessionClosed) {
                    flow = newTcpFlow(buf, header, now, result, previous, replaced)
                    tcpFlows[key] = flow
                    tcpFlowLog.add(flow)
                }
                NatTable.Recorded.CONFLICT -> {
                    count("dropped.natConflict")
                    flow?.trace(now, "conflict >", header, outbound = true)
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
            flow.trace(now, ">", header, outbound = true)
        } else {
            // 不是开头的包: 只查不记。查不到（没有会话，或者记着的是另一个 dp）就丢掉，不让它凭空建出一条会话。
            if (nat.lookupOutbound(buf, header, now) == NatTable.NOT_FOUND) {
                count("dropped.tcpWithoutSession")
                noteNotFound("outbound", flow, header.destinationPort, buf, header, now)
                flow?.trace(now, "dropped >", header, outbound = true)
                return
            }
            // 查到了，说明键上现在的流就是这个包所属的那条（dp 一样）。
            afterClose = flow != null && flow.sessionClosed
            flow?.trace(now, ">", header, outbound = true)
        }
        if (!NatRewriter.outbound(buf, header, proxyPort)) {
            count("dropped.rewriteFailed")
            return
        }
        if (writeTun(buf, header.totalLength)) {
            count("tcpOutboundRewritten")
            flow?.outboundRewritten?.incrementAndGet()
            if (flow != null && afterClose) {
                countSession("outboundRewrittenAfterClose")
                flow.outboundAfterClose.incrementAndGet()
            }
        }
    }

    private fun newTcpFlow(
        buf: ByteArray,
        header: PacketHeader,
        now: Long,
        recorded: String,
        previous: String,
        replaced: Boolean,
    ): TcpFlow {
        val remote = buf.copyOfRange(header.destinationAddressOffset, header.destinationAddressOffset + header.addressLength)
        return TcpFlow(
            ipv6 = header.isIpv6,
            sourcePort = header.sourcePort,
            remote = remote,
            remotePort = header.destinationPort,
            phase = phase,
            firstSeenMs = now - startedAt,
            startedMs = now,
            // 归属要用改写之前的地址查，所以在这里查，不等到代理接受连接。
            ownerUid = lookupOwner(OsConstants.IPPROTO_TCP, buf, header),
            recorded = recorded,
            previousOnKey = previous,
            replacedTableEntry = replaced,
        )
    }

    /** 同一个键（协议族、sp、R）上原来的那条流是什么情况。 */
    private fun previousOnKey(flow: TcpFlow?, remotePort: Int): String {
        if (flow == null) return "none"
        val state = if (flow.sessionClosed) "closed" else "open"
        return if (flow.remotePort == remotePort) "$state-same-port" else "$state-other-port"
    }

    private fun noteSyn(header: PacketHeader, recorded: String, previous: String, replaced: Boolean) {
        countSession("recorded.$recorded")
        val seen = SynSeen(phase, header.isIpv6, header.sourcePort, header.destinationPort, recorded, previous, replaced)
        if (synSeen.size < MAX_SYNS_REPORTED) synSeen.add(seen) else count("synNotListed")
    }

    /**
     * 一个包因为查不到会话被丢掉了: 按方向、按探针自己知道的情况、按包的种类各记一笔，事后才说得清它是哪一种。
     * [flow] 是键上现在的那条流，[remotePort] 是这个包要的 dp（入方向的包上没有 dp，传流的）。
     *
     * - `no-flow`: 这个键上从来没有过连接，是个零散的包。
     * - `replaced`: 键上现在是去另一个 dp 的连接，这个包是被顶掉的那条晚到的。
     * - `open-flow`、`closed-flow`: 键上就是这条连接，没关或者关闭中。这两种本来应该查得到。
     *
     * 头 [MAX_NOT_FOUND_REPORTED] 个另外各记一条: 两头的端口、远端属于哪一类、当时在做哪一步。
     */
    private fun noteNotFound(direction: String, flow: TcpFlow?, remotePort: Int, buf: ByteArray, header: PacketHeader, now: Long) {
        val why = when {
            flow == null -> "no-flow"
            flow.remotePort != remotePort -> "replaced"
            flow.sessionClosed -> "closed-flow"
            else -> "open-flow"
        }
        val flags = header.tcpFlags
        val kind = when {
            flags and TcpFlags.RST != 0 -> "rst"
            flags and TcpFlags.SYN != 0 -> "syn-ack"
            flags and TcpFlags.FIN != 0 -> "fin"
            header.payloadLength > 0 -> "data"
            else -> "ack"
        }
        countSession("notFound.$direction")
        countSession("notFoundDetail.$direction.$why.$kind")
        if (notFoundSeen.size >= MAX_NOT_FOUND_REPORTED) return
        // 两个方向的包，目的地址都是远端 R。
        val remote = buf.copyOfRange(header.destinationAddressOffset, header.destinationAddressOffset + header.addressLength)
        notFoundSeen.add(
            JSONObject()
                .put("direction", direction)
                .put("why", why)
                .put("kind", kind)
                .put("ipv6", header.isIpv6)
                .put("phase", phase)
                .put("millis", now - startedAt)
                .put("sourcePort", header.sourcePort)
                .put("destinationPort", header.destinationPort)
                .put("remoteClass", addressClass(remote)),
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
            // 先把会话标成关闭中，再关套接字: 关套接字引出的每一个包（排着队的数据、FIN、对它们的确认）
            // 都要经过虚拟网卡改写，这样它们全都算在"关闭之后"里。只标不删，这些包才查得到会话。
            if (flow != null) closeSession(flow)
            closeQuietly(socket)
            open.remove(socket)
        }
    }

    private fun closeSession(flow: TcpFlow) {
        // 按键关闭不核对 dp。键上已经换成别的连接时不关，不然关掉的是别人的会话。
        if (tcpFlows[FlowKey.of(flow.remote, 0, flow.remote.size, flow.sourcePort)] !== flow) {
            flow.sessionClose = "skipped: key reused by another connection"
            countSession("closeSkippedKeyReused")
        } else {
            val now = SystemClock.elapsedRealtime()
            val found = nat.close(flow.remote, flow.sourcePort, now)
            flow.trace(now, if (found) "close" else "close: no session")
            flow.sessionClosed = found
            flow.sessionClose = if (found) "closed" else "no session"
            // 探针停下时会把还开着的连接一起关掉，那些和连接自己结束的分开数。
            countSession(if (!found) "closeFoundNoSession" else if (stopped.get()) "closedAtStop" else "closed")
        }
        val waiter = settleWaiter
        if (waiter != null && phaseSettled(waiter.phase)) waiter.done.countDown()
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

    /** TCP 流的记录。[onlyPhase] 不是 null 时只要那一步里出现的。最多 [MAX_FLOWS_REPORTED] 条。 */
    fun tcpFlowsJson(onlyPhase: String? = null): JSONArray {
        val out = JSONArray()
        tcpFlowLog.asSequence()
            .filter { onlyPhase == null || it.phase == onlyPhase }
            .sortedBy { it.firstSeenMs }
            .take(MAX_FLOWS_REPORTED)
            .forEach { out.put(it.toJson()) }
        return out
    }

    fun tcpFlowCount(onlyPhase: String? = null, remotePort: Int? = null): Int =
        tcpFlowLog.count { (onlyPhase == null || it.phase == onlyPhase) && (remotePort == null || it.remotePort == remotePort) }

    /** 这一步里出现的 TCP 流里，有没有哪一条满足 [predicate]。 */
    fun anyTcpFlow(onlyPhase: String, remotePort: Int, predicate: (accepted: Boolean, upstream: String) -> Boolean): Boolean =
        tcpFlowLog.any { it.phase == onlyPhase && it.remotePort == remotePort && predicate(it.accepted, it.upstream) }

    /**
     * 等这一步里被代理接受的连接都做完（会话已经关闭，或者关闭时没找到），最多等 [timeoutMs]。
     * 不是隔一会儿查一次: 代理的线程每做完一条连接就来看一眼，都做完了才叫醒等的人。
     */
    fun awaitPhaseSettled(onlyPhase: String, timeoutMs: Long) {
        val waiter = SettleWaiter(onlyPhase)
        settleWaiter = waiter
        try {
            // 先登记再查: 登记之前做完的在这里查到，登记之后做完的会来叫醒。
            if (!phaseSettled(onlyPhase)) waiter.done.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            settleWaiter = null
        }
    }

    private fun phaseSettled(onlyPhase: String): Boolean =
        tcpFlowLog.none { it.phase == onlyPhase && it.accepted && it.sessionClose == TcpFlow.NOT_CLOSED }

    fun dnsJson(onlyPhase: String? = null): JSONArray {
        val out = JSONArray()
        for (seen in dnsSeen) {
            if (onlyPhase == null || seen.phase == onlyPhase) out.put(seen.toJson())
        }
        return out
    }

    /** 虚拟网卡上看到的每个 SYN（没有 ACK 的）和会话表给它的结果。[onlyPhase] 不是 null 时只要那一步里的。 */
    fun synJson(onlyPhase: String? = null): JSONArray {
        val out = JSONArray()
        for (seen in synSeen) {
            if (onlyPhase != null && seen.phase != onlyPhase) continue
            out.put(
                JSONObject()
                    .put("ipv6", seen.ipv6)
                    .put("phase", seen.phase)
                    .put("sourcePort", seen.sourcePort)
                    .put("remotePort", seen.remotePort)
                    .put("recorded", seen.recorded)
                    .put("previousOnKey", seen.previousOnKey)
                    .put("replacedTableEntry", seen.replacedTableEntry),
            )
        }
        return out
    }

    /** 会话表对发往 [remotePort]、源端口是 [sourcePort] 的每个 SYN 的回答，按先后。 */
    fun synResults(ipv6: Boolean, sourcePort: Int, remotePort: Int): JSONArray {
        val out = JSONArray()
        for (seen in synSeen) {
            if (seen.ipv6 == ipv6 && seen.sourcePort == sourcePort && seen.remotePort == remotePort) out.put(seen.recorded)
        }
        return out
    }

    /**
     * 会话表的新规则在真实转发里的情况: 记了几条、关了几条、关闭之后又改写了多少个包、有多少个包查不到会话。
     * 查不到的另外按 [noteNotFound] 的分类列出来。
     */
    fun sessionTableJson(): JSONObject {
        val recorded = JSONObject()
        val notFoundDetail = JSONObject()
        for (name in sessionCounters.keys.sorted()) {
            val value = sessionCounters[name]?.get() ?: 0
            if (name.startsWith(RECORDED_PREFIX)) recorded.put(name.removePrefix(RECORDED_PREFIX), value)
            if (name.startsWith(NOT_FOUND_DETAIL_PREFIX)) notFoundDetail.put(name.removePrefix(NOT_FOUND_DETAIL_PREFIX), value)
        }
        return JSONObject()
            .put("recorded", recorded)
            .put("sessionsClosed", sessionCount("closed"))
            .put("sessionsClosedAtStop", sessionCount("closedAtStop"))
            .put("closeFoundNoSession", sessionCount("closeFoundNoSession"))
            .put("closeSkippedKeyReused", sessionCount("closeSkippedKeyReused"))
            .put("outboundRewrittenAfterClose", sessionCount("outboundRewrittenAfterClose"))
            .put("inboundRewrittenAfterClose", sessionCount("inboundRewrittenAfterClose"))
            .put("outboundNotFound", sessionCount("notFound.outbound"))
            .put("inboundNotFound", sessionCount("notFound.inbound"))
            .put("notFoundDetail", notFoundDetail)
            .put("notFoundFirst", notFoundSeen.fold(JSONArray()) { array, item -> array.put(item) })
            // 没被代理接受过的连接没有人去关它的会话，只能等它自己过期。
            .put("flowsNeverAccepted", tcpFlowLog.count { !it.accepted })
            .put("flowsTotal", tcpFlowLog.size)
            .put("tableSizeAtEnd", nat.size)
            .put("synOnTun", synJson())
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
        out.put("tcpFlows", tcpFlowLog.size)
        out.put("natTableSize", nat.size)
        if (lastTunWriteError.isNotEmpty()) out.put("lastTunWriteError", lastTunWriteError)
        return out
    }

    private fun count(name: String) {
        counters.getOrPut(name) { AtomicLong() }.incrementAndGet()
    }

    private fun countSession(name: String) {
        sessionCounters.getOrPut(name) { AtomicLong() }.incrementAndGet()
    }

    private fun sessionCount(name: String): Long = sessionCounters[name]?.get() ?: 0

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
            .put("packetsAfterProxyClose", outboundAfterClose.get() + inboundAfterClose.get())
            .put("natRecorded", recorded)
            .put("previousOnKey", previousOnKey)
            .put("replacedTableEntry", replacedTableEntry)
            .put("sessionClose", sessionClose)
            .put("outboundRewrittenAfterClose", outboundAfterClose.get())
            .put("inboundRewrittenAfterClose", inboundAfterClose.get())
            .put("firstPackets", traceJson())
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
        private const val MAX_SYNS_REPORTED = 120
        private const val MAX_NOT_FOUND_REPORTED = 16
        private const val RECORDED_PREFIX = "recorded."
        private const val NOT_FOUND_DETAIL_PREFIX = "notFoundDetail."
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
    /** 第一个包的时刻（开机以来的毫秒数）。 */
    val startedMs: Long,
    val ownerUid: String,
    /** 会话表给这条连接的 SYN 的结果。 */
    val recorded: String,
    /** 同一个键上原来的那条流的情况，见 VpnForwarder.previousOnKey。 */
    val previousOnKey: String,
    /** 记这条连接时会话表的条数没有变: 它顶掉了表里原来的一条。 */
    val replacedTableEntry: Boolean,
) {
    val synSeen = AtomicInteger()
    val outboundRewritten = AtomicInteger()
    val synAckOnTun = AtomicInteger()
    val inboundRewritten = AtomicInteger()
    val outboundAfterClose = AtomicInteger()
    val inboundAfterClose = AtomicInteger()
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

    /** 代理做完这条连接、会话表里已经把它标成关闭中。 */
    @Volatile var sessionClosed = false

    /** 关闭会话的结果；代理还没做完时是 [NOT_CLOSED]。 */
    @Volatile var sessionClose = NOT_CLOSED

    private val traced = ArrayList<String>()

    /**
     * 记下这条流在虚拟网卡上的头 [MAX_TRACED] 个包和会话关闭的时刻，事后才看得出先后。每一项是
     * "离第一个包多少毫秒 方向 标志位 负载长度 [发往的端口]": `>` 是 App 发出的，`<` 是代理回的，
     * 标志位 S、F、R、P、A 分别是 SYN、FIN、RST、PSH、ACK。出方向的包带上它要去的端口:
     * 同一个键上换过连接时，靠它分清一个包是哪条连接的。只记这些，不记内容。
     */
    fun trace(now: Long, what: String, header: PacketHeader? = null, outbound: Boolean = false) {
        synchronized(traced) {
            if (traced.size >= MAX_TRACED) return
            val text = StringBuilder().append(now - startedMs).append("ms ").append(what)
            if (header != null) {
                val flags = header.tcpFlags
                text.append(' ')
                if (flags and TcpFlags.SYN != 0) text.append('S')
                if (flags and TcpFlags.FIN != 0) text.append('F')
                if (flags and TcpFlags.RST != 0) text.append('R')
                if (flags and TcpFlags.PSH != 0) text.append('P')
                if (flags and TcpFlags.ACK != 0) text.append('A')
                if (header.payloadLength > 0) text.append(' ').append(header.payloadLength)
                if (outbound) text.append(" to ").append(header.destinationPort)
            }
            traced.add(text.toString())
        }
    }

    fun traceJson(): JSONArray = synchronized(traced) { traced.fold(JSONArray()) { array, item -> array.put(item) } }

    companion object {
        const val NOT_CLOSED = "not-closed"
        private const val MAX_TRACED = 24
    }
}

/** 在等 [phase] 这一步里的连接都做完的人。 */
internal class SettleWaiter(val phase: String) {
    val done = CountDownLatch(1)
}

/** 虚拟网卡上看到的一个开头的 SYN，和会话表给它的结果。 */
internal class SynSeen(
    val phase: String,
    val ipv6: Boolean,
    val sourcePort: Int,
    val remotePort: Int,
    val recorded: String,
    val previousOnKey: String,
    val replacedTableEntry: Boolean,
)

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
