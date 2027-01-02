package io.github.handsomevictor.accessmonitor.capture

import io.github.handsomevictor.accessmonitor.core.net.FlowProtocol
import io.github.handsomevictor.accessmonitor.core.net.IpAddress
import io.github.handsomevictor.accessmonitor.core.net.PacketCodec
import io.github.handsomevictor.accessmonitor.core.net.PacketHeader
import io.github.handsomevictor.accessmonitor.core.net.VirtualDns
import java.io.Closeable
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.StandardProtocolFamily
import java.nio.ByteBuffer
import java.nio.channels.CancelledKeyException
import java.nio.channels.ClosedSelectorException
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.UnsupportedAddressTypeException
import java.util.concurrent.ConcurrentLinkedQueue

/** 往 VPN 网卡写一个包。返回写成了没有。几个线程会同时调（每次写是完整的一个包）。 */
internal fun interface TunWriter {
    fun write(packet: ByteArray, length: Int): Boolean
}

/**
 * UDP 的转发: 每条流（应用的源端口 → 远端地址和端口）用一个不走 VPN 的套接字替应用收发。
 *
 * - 出方向: 读网卡的线程读到应用的 UDP 包，调 [send]，把负载从这条流的套接字发出去。
 * - 入方向: 远端回的包由这里的线程收到，现造一个 `R:dp → A:sp` 的 IP 包写回 VPN 网卡，应用就收到了。
 * - 目的端口是 53 的流，回来的包另外交给 [DnsCache] 看（域名查询的应答）。只看，不改，不留。
 *   别的 UDP（包括 443 上的 QUIC）只记地址、端口和字节数。
 *
 * **线程。** 收包用一个线程，所有的流在一个选择器上，没有包时睡在 `select()` 里，不定时醒来。
 * 发包直接在读网卡的线程上做（不阻塞: 系统的发送缓冲满了就丢这一个包，和 UDP 平时一样）。
 *
 * **回收。** 一条流超过 [idleMs] 没有包就关掉；域名查询的流只留 [dnsIdleMs]（一问一答就完了，而且每次查询都换一个源端口，
 * 留久了很快就占满）。回收不靠定时: [expire] 由读网卡的线程在本来就醒着的时候顺手调，表满的时候也先回收一遍。
 * 关掉的流再来包时重新开一条，对应用来说只是换了一个对外的源端口。
 *
 * **上限。** 同时最多 [maxFlows] 条。满了、回收以后还是满，新的流的包就丢掉（不挤掉还在用的）。
 *
 * **多播和广播** 的包不转发: 它们是发给本地网络上的邻居的，替应用从另一个套接字发出去没有意义。
 *
 * **发给虚拟域名服务器的查询**（[redirect]，为什么有虚拟地址见 [VirtualDns]）: 套接字连的不是包上写的那个地址，
 * 而是现在底下那张网的域名服务器（端口不变）；它的地址族可以和应用用的不一样。流还是按包上的虚拟地址记在表里，
 * 回包也以虚拟地址的名义造出来写回网卡，所以应用那一头看不出区别；记录里写的是真实的服务器。
 * - 每个包来的时候都问一次"现在的服务器是谁"。和这条流开的时候不一样了（底下的网换了）: 旧的套接字是连在旧的网上的，
 *   关掉，换一个新的。所以解析的一方重发查询时，自然发到新的网的服务器上。
 * - 现在没有任何底下的网: 包丢掉。
 * - 虚拟地址上别的端口: 包丢掉（那里没有东西）。
 */
internal class UdpRelay(
    private val protector: SocketProtector,
    private val flows: FlowSink,
    private val dns: DnsCache,
    private val tun: TunWriter,
    private val clock: () -> Long,
    private val maxFlows: Int = MAX_FLOWS,
    private val idleMs: Long = IDLE_MS,
    private val dnsIdleMs: Long = DNS_IDLE_MS,

    /** 域名查询用的端口。只有测试会换（电脑上绑不了 53 端口）。 */
    private val dnsPort: Int = DNS_PORT,

    /** 发给虚拟域名服务器的查询往哪转。null 是没有虚拟地址，所有的包都照包上写的地址发（只有测试这样用）。 */
    private val redirect: DnsRedirect? = null,
) : Closeable {

    private class Key(var ipv6: Boolean, var sourcePort: Int, var remotePort: Int, var high: Long, var low: Long) {
        override fun equals(other: Any?): Boolean =
            other is Key && ipv6 == other.ipv6 && sourcePort == other.sourcePort && remotePort == other.remotePort &&
                high == other.high && low == other.low

        override fun hashCode(): Int {
            var hash = (sourcePort * 31 + remotePort) * 31 + if (ipv6) 1 else 0
            hash = hash * 31 + (high xor (high ushr 32)).toInt()
            hash = hash * 31 + (low xor (low ushr 32)).toInt()
            return hash
        }
    }

    private class Flow(
        val key: Key,
        val channel: DatagramChannel,

        /** 应用那一头的地址（VPN 网卡的地址）和端口。 */
        val client: ByteArray,
        val clientPort: Int,
        val remote: ByteArray,
        val remotePort: Int,

        /** 这条流的套接字连的是哪个真实的域名服务器。不是发给虚拟地址的流是 null（套接字连的就是 [remote]）。 */
        val upstream: DnsUpstream?,
        val live: LiveFlow,
    ) {
        @Volatile
        var lastActiveMs: Long = 0
    }

    private val selector: Selector = Selector.open()
    private val thread = Thread({ loop() }, THREAD_NAME)
    private val lock = Any()

    // 下面两个在锁里用。
    private val table = HashMap<Key, Flow>()
    private val probe = Key(false, 0, 0, 0, 0)

    // 新开的流等着登记到选择器上。登记只能在收包的线程上做（它睡在 select() 里时别的线程登记会卡住）。
    private val toRegister = ConcurrentLinkedQueue<Flow>()

    // 只在收包的线程上用。
    private val received: ByteBuffer = ByteBuffer.allocate(MAX_PACKET)
    private val packet = ByteArray(MAX_PACKET)

    @Volatile
    private var running = true

    /** 现在开着几条流。 */
    val openFlows: Int get() = synchronized(lock) { table.size }

    /** 因为超过上限、套接字开不了、protect 失败，或者是发给虚拟域名服务器而现在转不出去（没有网、端口上没有东西）而丢掉的包数。 */
    @Volatile
    var dropped: Long = 0
        private set

    fun start() {
        thread.start()
    }

    /**
     * 应用发出的一个 UDP 包（[header] 是对 [buf] 解析出来的）: 从这条流的套接字发出去。
     * 只在读网卡的线程上调。
     */
    fun send(buf: ByteArray, header: PacketHeader, nowMs: Long) {
        val at = header.destinationAddressOffset
        val size = header.addressLength
        if (isMulticastOrBroadcast(buf, at, size)) {
            dropped++
            return
        }
        // 发给虚拟域名服务器的: 套接字要连到现在底下那张网的服务器上。
        val verdict = redirect?.virtual?.udp(buf, at, size, header.destinationPort) ?: VirtualDns.Verdict.NOT_VIRTUAL
        if (verdict == VirtualDns.Verdict.REFUSE) {
            dropped++
            return
        }
        val virtual = verdict == VirtualDns.Verdict.FORWARD
        val upstream = if (virtual) redirect?.upstream?.current() else null
        val flow: Flow
        synchronized(lock) {
            if (!running) return
            setProbe(buf, at, size, header.sourcePort, header.destinationPort)
            var found = table[probe]
            if (found != null && found.upstream != upstream) {
                // 底下的网换了（或者没了）: 这条流的套接字连的是原来那张网的服务器，不能接着用。
                table.remove(found.key)
                release(found)
                found = null
            }
            if (virtual && upstream == null) {
                // 现在没有底下的网，没有地方可以转。解析的一方会重发。
                dropped++
                return
            }
            if (found == null) {
                if (table.size >= maxFlows) {
                    expireLocked(nowMs)
                    if (table.size >= maxFlows) {
                        dropped++
                        return
                    }
                }
                found = open(buf, header, upstream)
                if (found == null) {
                    dropped++
                    return
                }
                table[found.key] = found
                toRegister.add(found)
                selector.wakeup()
            }
            found.lastActiveMs = nowMs
            flow = found
        }
        try {
            flow.channel.write(ByteBuffer.wrap(buf, header.payloadOffset, header.payloadLength))
            flow.live.addUp(header.payloadLength)
        } catch (_: IOException) {
            // 发不出去（网络断了、对方说端口不通）: 这条流关掉。应用再发时重新开一条。
            closeFlow(flow)
        }
    }

    /** 关掉太久没有包的流。返回关了几条。读网卡的线程在本来就醒着的时候顺手调。 */
    fun expire(nowMs: Long): Int = synchronized(lock) { expireLocked(nowMs) }

    private fun expireLocked(nowMs: Long): Int {
        var count = 0
        val each = table.values.iterator()
        while (each.hasNext()) {
            val flow = each.next()
            val limit = if (flow.remotePort == dnsPort) dnsIdleMs else idleMs
            if (nowMs - flow.lastActiveMs > limit) {
                each.remove()
                release(flow)
                count++
            }
        }
        return count
    }

    /** [upstream]: 这个包是发给虚拟域名服务器的，套接字连到它指的真实的服务器；不是的话是 null，连包上写的地址。 */
    private fun open(buf: ByteArray, header: PacketHeader, upstream: DnsUpstream?): Flow? {
        val size = header.addressLength
        val remote = buf.copyOfRange(header.destinationAddressOffset, header.destinationAddressOffset + size)
        // 真实的服务器的地址族可以和包的不一样（应用用 IPv4 问虚拟地址，底下那张网只有 IPv6 的服务器）。
        val ipv6 = if (upstream == null) header.isIpv6 else upstream.address is Inet6Address
        val channel = try {
            DatagramChannel.open(if (ipv6) StandardProtocolFamily.INET6 else StandardProtocolFamily.INET)
        } catch (_: IOException) {
            return null
        } catch (_: UnsupportedOperationException) {
            return null
        }
        try {
            channel.configureBlocking(false)
            // 没有 protect() 成功就不能往外发: 发出去的包会再进 VPN 网卡，转成死循环。
            if (!protector.protect(channel.socket())) {
                channel.close()
                return null
            }
            channel.connect(InetSocketAddress(upstream?.address ?: InetAddress.getByAddress(remote), header.destinationPort))
        } catch (_: IOException) {
            closeQuietly(channel)
            return null
        } catch (_: UnsupportedAddressTypeException) {
            // 这个套接字连不了这种地址。
            closeQuietly(channel)
            return null
        } catch (_: SecurityException) {
            // 联网的权限中途被关掉了。
            closeQuietly(channel)
            return null
        }
        val client = buf.copyOfRange(header.sourceAddressOffset, header.sourceAddressOffset + size)
        return Flow(
            key = Key(probe.ipv6, probe.sourcePort, probe.remotePort, probe.high, probe.low),
            channel = channel,
            client = client,
            clientPort = header.sourcePort,
            remote = remote,
            remotePort = header.destinationPort,
            upstream = upstream,
            // 记录里写实际转发到的地址；问归属用应用连的那个地址（见 FlowSink.opened）。
            live = flows.opened(FlowProtocol.UDP, remote, header.sourcePort, header.destinationPort, upstream?.address?.address ?: remote),
        )
    }

    private fun loop() {
        try {
            // NOROLL-OK: 事件循环。没有包时线程睡在 select() 里，没有超时，不定时醒来。
            while (running) {
                selector.select()
                var flow = toRegister.poll()
                while (flow != null) {
                    register(flow)
                    flow = toRegister.poll()
                }
                val keys = selector.selectedKeys().iterator()
                while (keys.hasNext()) {
                    val key = keys.next()
                    keys.remove()
                    receive(key)
                }
            }
        } catch (_: IOException) {
            // 选择器坏了: 下面全部关掉。
        } catch (_: ClosedSelectorException) {
            // 同上。
        } finally {
            shutdown()
        }
    }

    private fun register(flow: Flow) {
        try {
            flow.channel.register(selector, SelectionKey.OP_READ, flow)
        } catch (_: IOException) {
            // 登记之前已经被回收了。
        }
    }

    private fun receive(key: SelectionKey) {
        val flow = key.attachment() as? Flow ?: return
        try {
            if (!key.isValid || !key.isReadable) return
            // 一次醒来最多收这么多个，别让一条很忙的流饿着别的流。
            var budget = RECEIVE_BATCH
            while (budget-- > 0) {
                received.clear()
                val length = flow.channel.read(received)
                if (length <= 0) break
                flow.lastActiveMs = clock()
                flow.live.addDown(length)
                if (flow.remotePort == dnsPort) dns.learn(received.array(), 0, length, flow.live)
                // 回包 R:dp → A:sp，现造一个 IP 包写回 VPN 网卡。
                val size = PacketCodec.writeUdp(
                    out = packet,
                    outOffset = 0,
                    source = flow.remote,
                    sourceOffset = 0,
                    destination = flow.client,
                    destinationOffset = 0,
                    addressLength = flow.remote.size,
                    sourcePort = flow.remotePort,
                    destinationPort = flow.clientPort,
                    payload = received.array(),
                    payloadOffset = 0,
                    payloadLength = length,
                )
                if (size > 0) tun.write(packet, size)
            }
        } catch (_: IOException) {
            // 收不了（对方说端口不通、套接字被回收了）: 这条流关掉。
            closeFlow(flow)
        } catch (_: CancelledKeyException) {
            closeFlow(flow)
        }
    }

    /** 关掉一条流。它已经被换成别的流、或者已经关过时什么都不做。 */
    private fun closeFlow(flow: Flow) {
        synchronized(lock) {
            if (table[flow.key] === flow) table.remove(flow.key)
        }
        release(flow)
    }

    private fun release(flow: Flow) {
        closeQuietly(flow.channel)
        flow.live.close()
    }

    /** 停下，关掉所有的流。可以重复调。 */
    override fun close() {
        synchronized(lock) { running = false }
        try {
            selector.wakeup()
        } catch (_: ClosedSelectorException) {
            return
        }
        if (thread.isAlive && Thread.currentThread() !== thread) {
            try {
                thread.join(JOIN_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        } else if (thread.state == Thread.State.NEW) {
            shutdown()
        }
    }

    private fun shutdown() {
        val all = synchronized(lock) {
            running = false
            val flows = table.values.toList()
            table.clear()
            flows
        }
        for (flow in all) release(flow)
        closeQuietly(selector)
    }

    private fun setProbe(buf: ByteArray, at: Int, size: Int, sourcePort: Int, remotePort: Int) {
        val ipv6 = size == IpAddress.IPV6_LENGTH
        probe.ipv6 = ipv6
        probe.sourcePort = sourcePort
        probe.remotePort = remotePort
        probe.high = if (ipv6) long(buf, at) else 0L
        probe.low = if (ipv6) long(buf, at + Long.SIZE_BYTES) else int(buf, at)
    }

    private fun int(buf: ByteArray, at: Int): Long =
        ((buf[at].toLong() and 0xFF) shl 24) or ((buf[at + 1].toLong() and 0xFF) shl 16) or
            ((buf[at + 2].toLong() and 0xFF) shl 8) or (buf[at + 3].toLong() and 0xFF)

    private fun long(buf: ByteArray, at: Int): Long = (int(buf, at) shl 32) or int(buf, at + Int.SIZE_BYTES)

    private fun isMulticastOrBroadcast(buf: ByteArray, at: Int, size: Int): Boolean {
        val first = buf[at].toInt() and 0xFF
        // IPv6 的多播是 ff00::/8。IPv4 的多播是 224 到 239 开头，再往上（240 到 255，包括广播地址）也都不是普通的主机地址。
        return if (size == IpAddress.IPV6_LENGTH) first == 0xFF else first >= IPV4_MULTICAST_FIRST
    }

    private fun closeQuietly(closeable: Closeable) {
        try {
            closeable.close()
        } catch (_: IOException) {
            // 关不掉也没有别的可做。
        }
    }

    companion object {
        const val THREAD_NAME = "capture-udp"

        /** 同时最多这么多条流。每条占一个文件描述符。 */
        const val MAX_FLOWS = 512

        /** 一条流多久没有包就关掉。和常见的 NAT 设备对 UDP 的保留时间一个量级。 */
        const val IDLE_MS = 60_000L

        /** 域名查询的流多久没有包就关掉。够等一次重发的应答。 */
        const val DNS_IDLE_MS = 10_000L

        const val DNS_PORT = 53

        /** 一个 IP 包最长这么多字节。 */
        private const val MAX_PACKET = 65_535

        private const val RECEIVE_BATCH = 32
        private const val IPV4_MULTICAST_FIRST = 224
        private const val JOIN_MS = 2_000L
    }
}
