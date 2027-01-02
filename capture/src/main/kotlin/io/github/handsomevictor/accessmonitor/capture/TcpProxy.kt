package io.github.handsomevictor.accessmonitor.capture

import io.github.handsomevictor.accessmonitor.core.net.FlowProtocol
import io.github.handsomevictor.accessmonitor.core.net.HostSniffer
import io.github.handsomevictor.accessmonitor.core.net.NatTable
import io.github.handsomevictor.accessmonitor.core.net.Sniffed
import io.github.handsomevictor.accessmonitor.core.net.VirtualDns
import java.io.Closeable
import java.io.IOException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.StandardSocketOptions
import java.nio.ByteBuffer
import java.nio.channels.CancelledKeyException
import java.nio.channels.ClosedSelectorException
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.channels.UnresolvedAddressException
import java.nio.channels.UnsupportedAddressTypeException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 代理要用的会话表的两个操作。代理只拿得到这两个，所以它关会话时只能用核对远端端口的那一种。
 */
internal interface ProxySessions {
    /** 对端是 [remote]:[sourcePort] 的连接原来要去的远端端口。没有记录返回 [NatTable.NOT_FOUND]。 */
    fun lookup(remote: ByteArray, sourcePort: Int, nowMs: Long): Int

    /** 把会话标成关闭中。只有记着的远端端口是 [remotePort] 时才关（见 [NatTable.close]）。 */
    fun close(remote: ByteArray, sourcePort: Int, remotePort: Int, nowMs: Long): Boolean
}

/** [ProxySessions] 的正式实现: 就是 [NatTable]。 */
internal class NatSessions(private val table: NatTable) : ProxySessions {
    override fun lookup(remote: ByteArray, sourcePort: Int, nowMs: Long): Int = table.lookup(remote, sourcePort, nowMs)

    override fun close(remote: ByteArray, sourcePort: Int, remotePort: Int, nowMs: Long): Boolean =
        table.close(remote, sourcePort, remotePort, nowMs)
}

/**
 * 让一个套接字不走 VPN。本应用自己留在 VPN 里，所以往外的每个套接字都要先过这一关，
 * 不然它发出去的包会再进 VPN 网卡，再绕回代理，转成死循环。返回 false 就不能用这个套接字往外连。
 */
internal interface SocketProtector {
    fun protect(socket: Socket): Boolean
    fun protect(socket: DatagramSocket): Boolean
}

/**
 * 本机的 TCP 代理: 接住被改写过来的连接，替应用连到它原来要去的地方，两个方向搬字节。
 *
 * 记号同 `NatRewriter`: 应用的包 `A:sp → R:dp` 被改写成 `R:sp → A:P`，P 就是这里监听的端口。
 * 所以每条接进来的连接，对端的地址和端口正好是 `R:sp`，拿它查会话表得到 `dp`，再往外连 `R:dp`。
 *
 * **一个线程，不阻塞。** 所有的连接都在一个选择器上，没有事件时线程睡在 `select()` 里，不定时醒来。
 * 没有任何超时: 往外连不通由系统自己的连接超时报上来，空着的连接由两头自己关。
 *
 * **不在等事件的那一头。** 一条连接的某一头常常什么事件都不等: 往外连通之前应用那一头不读；一头读到头了又没有要写给它的；
 * 另一头有没写完的数据时这一头暂停读。这样的一头要是出了错（对方复位）或者两个方向都结束了，系统每次都会马上把它报给选择器，
 * 而选择器因为它什么都不等，不把它算作选中: `select()` 马上回来、一个键都没有，再等又马上回来，线程就这样空转，
 * 直到这条连接因为别的原因被关掉。所以 `select()` 一个键都没有选中就回来时，把不在等事件的那几头查一遍（[inspect]）:
 * - 出了错的: 整条连接复位关掉。应用那一头已经没了的连接不留着占名额。
 * - 两个方向都结束了、只是另一头还有数据没送完的: 把这一头从选择器上拿下来（[park]），数据照常送完。要它再等事件时重新登记。
 * - 查不出来的: 也拿下来。拿下来的一头不会再让选择器白醒，只是它以后出错不会马上知道。
 * 这一查问的是系统（[SocketConditions]），选择器自己不提供。别的线程也可以要求查一遍（[sweep]）:
 * 在"一头不等事件时系统不来报"的那种选择器上，已经复位的连接靠它收掉。
 *
 * **搬字节。** 读进一块公用的缓冲，马上写给另一头。另一头一时写不完时，剩下的另存一份，
 * 同时停止从这一头读（让系统的流量控制去拦住发送方），写完了再接着读。所以每条连接平时不占缓冲。
 * 应用发出的方向另外喂给 [HostSniffer] 看域名；它只是旁观，转发不等它。字节只数个数，不留。
 *
 * **应用那一头的 `connect()` 总是先成功。** 应用连的其实是本机的代理，握手是内核替代理应的，
 * 这时代理还没有往外连。往外连不通时，应用看到的不是"连不上"，而是连上以后马上被复位。
 * 所以往外连失败、[SocketProtector.protect] 失败、任何一头出错，都把应用那一头**复位**（不是正常结束）:
 * 应用才知道这是出错，不是对方说完了。往外连通之前不从应用那一头读，应用先发的数据留在系统的缓冲里。
 *
 * **关闭的顺序: 先关会话，再关套接字。** 见 [close] 上面的说明。
 *
 * **不认识的连接。** 对端查不到会话的连接不是从 VPN 网卡绕过来的（监听的是所有地址，别的设备也连得到这个端口）:
 * 马上复位，不往外连。
 *
 * **发给虚拟域名服务器的连接**（[redirect]，为什么有虚拟地址见 [VirtualDns]）: 应用要连的是配给 VPN 的虚拟地址时，
 * 往外连的是现在底下那张网的域名服务器（端口不变，地址族可以和应用用的不一样）。会话表里和应用那一头，
 * 远端仍然是虚拟地址；记录里写的是真实的服务器。
 * - 只有明文查询和加密查询的端口这样转。加密查询的端口不拦: 真实的服务器不支持时往外连不通，应用那一头被复位，
 *   系统自己退回明文查询。
 * - 虚拟地址上别的端口、现在没有任何底下的网: 马上复位，不往外连（没有地方可以连），也不记。
 * - 连接开着的时候底下的网换了，不特别处理: 往外的那一头会断，两头都复位，发起的一方重连时连到新的服务器上。
 *
 * **上限。** 同时最多 [maxConnections] 条。超过的新连接马上复位: 每条连接占两个文件描述符，不设上限的话
 * 一个应用开很多连接就能把本应用的文件描述符用光，连数据库都打不开。
 */
internal class TcpProxy(
    private val sessions: ProxySessions,
    private val protector: SocketProtector,
    private val flows: FlowSink,
    private val clock: () -> Long,
    private val maxConnections: Int = MAX_CONNECTIONS,

    /**
     * 在哪个地址上监听。null 是所有地址: 改写过来的连接，目的地址是 VPN 网卡的 IPv4 或 IPv6 地址，一个监听口两种都接。
     * 只有测试会指定（在电脑上只听回环地址，免得和别的程序的端口撞上）。
     */
    bindAddress: InetAddress? = null,

    /** 发给虚拟域名服务器的连接往哪转。null 是没有虚拟地址，所有的连接都照应用要连的地址往外连（只有测试这样用）。 */
    private val redirect: DnsRedirect? = null,

    /** 问一个套接字现在的状况（见类说明的"不在等事件的那一头"）。默认的是"问不到"，只有测试这样用。 */
    private val conditions: SocketConditions = SocketConditions { SocketCondition.UNKNOWN },
) : Closeable {

    /** 连接的一头。 */
    private class Side(val channel: SocketChannel) {
        var key: SelectionKey? = null

        /** 等着写进这一头的字节。没有是 null。 */
        var pending: ByteBuffer? = null

        /** 从这一头读到头了（对方不再发了）。 */
        var readEnded = false

        /** 这一头的发送方向已经关了（要给它的都给完了）。 */
        var outputShut = false

        /** 这一头两个方向都结束了: 它再出什么事都和这条连接没有关系了，不用再问。 */
        var finished = false
    }

    private class Connection(
        val app: Side,
        val upstream: Side,
        val remote: ByteArray,
        val sourcePort: Int,
        val remotePort: Int,
        val flow: LiveFlow,
    ) {
        val sniffer = HostSniffer()
        var closed = false
    }

    private val selector: Selector = Selector.open()
    private val server: ServerSocketChannel = ServerSocketChannel.open()
    private val thread = Thread({ loop() }, THREAD_NAME)

    // 只在代理的线程上用。
    private val connections = HashSet<Connection>()
    private val buffer: ByteBuffer = ByteBuffer.allocate(BUFFER_SIZE)
    private val guard = EmptySelectGuard()

    // 别的线程要求查一遍不在等事件的那几头。
    private val sweepAsked = AtomicBoolean(false)

    @Volatile
    private var running = true

    /** 监听的端口，就是改写时用的 P。 */
    val port: Int

    /** 现在开着几条连接。 */
    @Volatile
    var openConnections: Int = 0
        private set

    /** 因为查不到会话、超过上限，或者是发给虚拟域名服务器而现在转不出去（端口上没有东西、没有网）而被拒绝的连接数。 */
    @Volatile
    var rejected: Long = 0
        private set

    init {
        try {
            server.configureBlocking(false)
            server.bind(if (bindAddress == null) InetSocketAddress(0) else InetSocketAddress(bindAddress, 0), BACKLOG)
            port = server.socket().localPort
            server.register(selector, SelectionKey.OP_ACCEPT)
        } catch (e: IOException) {
            closeQuietly(server)
            closeQuietly(selector)
            throw e
        }
    }

    fun start() {
        thread.start()
    }

    /**
     * 让代理的线程把不在等事件的那几头查一遍（[inspect]）。任何线程都可以调，马上返回；连着调很多次也只查一次。
     * 读网卡的线程在本来就醒着的时候顺手调，不定时。
     */
    fun sweep() {
        if (!sweepAsked.compareAndSet(false, true)) return
        try {
            selector.wakeup()
        } catch (_: ClosedSelectorException) {
            // 已经停了: 没有什么可查的。
        }
    }

    /** 停下，关掉所有的连接（每一条都是先关会话、再关套接字）。可以重复调。 */
    override fun close() {
        running = false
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
            // 还没开始跑就要停: 没有线程来收拾，这里收拾。
            shutdown()
        }
    }

    private fun loop() {
        try {
            // NOROLL-OK: 事件循环。没有连接在收发时线程睡在 select() 里，没有超时，不定时醒来。
            while (running) {
                selector.select()
                val asked = sweepAsked.getAndSet(false)
                val selected = selector.selectedKeys()
                // 一个键都没有选中就回来了，又不是别人叫的: 有一头不在等事件，却出了事（见类说明）。
                val unexplained = selected.isEmpty() && !asked
                val keys = selected.iterator()
                while (keys.hasNext()) {
                    val key = keys.next()
                    keys.remove()
                    dispatch(key)
                }
                if (!running) break
                if (unexplained) {
                    if (guard.fruitless(acted = inspect())) parkAllIdle()
                } else {
                    guard.reset()
                    if (asked) inspect()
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

    private fun dispatch(key: SelectionKey) {
        val connection = key.attachment() as? Connection
        try {
            if (!key.isValid) return
            if (connection == null) {
                if (key.isAcceptable) acceptAll()
                return
            }
            val fromUpstream = key === connection.upstream.key
            val side = if (fromUpstream) connection.upstream else connection.app
            val other = if (fromUpstream) connection.app else connection.upstream
            if (fromUpstream && key.isConnectable) {
                if (side.channel.finishConnect()) connected(connection)
                return
            }
            if (key.isWritable) flush(connection, to = side, from = other)
            if (!connection.closed && key.isValid && key.isReadable) pump(connection, from = side, to = other, outbound = !fromUpstream)
        } catch (_: IOException) {
            // 任何一头出错（对方复位、往外连不通）: 两头都复位。
            if (connection != null) close(connection, abort = true)
        } catch (_: CancelledKeyException) {
            if (connection != null) close(connection, abort = true)
        }
    }

    private fun acceptAll() {
        var channel = server.accept()
        while (channel != null) {
            try {
                accepted(channel)
            } catch (_: IOException) {
                abort(channel)
            }
            channel = server.accept()
        }
    }

    private fun accepted(app: SocketChannel) {
        val now = clock()
        val peer = app.remoteAddress as? InetSocketAddress
        val remote = peer?.address?.address
        val remotePort = if (peer == null || remote == null) NatTable.NOT_FOUND else sessions.lookup(remote, peer.port, now)
        if (peer == null || remote == null || remotePort == NatTable.NOT_FOUND) {
            // 不是从 VPN 网卡绕过来的连接: 不认。
            rejected++
            abort(app)
            return
        }
        val sourcePort = peer.port
        if (connections.size >= maxConnections) {
            rejected++
            sessions.close(remote, sourcePort, remotePort, now)
            abort(app)
            return
        }
        // 往外连哪个地址: 平时就是应用要连的那个（null）；发给虚拟域名服务器的，是现在底下那张网的服务器。
        // 记录里写的也是这个地址（见 FlowSink.opened）；问归属、关会话用的始终是应用要连的那个。
        // 服务器的地址用系统给的那个对象，不从字节重建: IPv6 的本地链路地址带着"从哪个网卡走"。
        var target: InetAddress? = null
        val verdict = redirect?.virtual?.tcp(remote, remotePort) ?: VirtualDns.Verdict.NOT_VIRTUAL
        if (verdict != VirtualDns.Verdict.NOT_VIRTUAL) {
            val real = if (verdict == VirtualDns.Verdict.FORWARD) redirect?.upstream?.current() else null
            if (real == null) {
                // 虚拟地址上这个端口没有东西，或者现在没有底下的网: 没有地方可以连。
                rejected++
                sessions.close(remote, sourcePort, remotePort, now)
                abort(app)
                return
            }
            target = real.address
        }
        val upstream = try {
            SocketChannel.open()
        } catch (_: IOException) {
            // 文件描述符用光了之类: 这条连接做不了。
            rejected++
            sessions.close(remote, sourcePort, remotePort, now)
            abort(app)
            return
        }
        val flow = flows.opened(FlowProtocol.TCP, remote, sourcePort, remotePort, target?.address ?: remote)
        val connection = Connection(Side(app), Side(upstream), remote, sourcePort, remotePort, flow)
        connections.add(connection)
        openConnections = connections.size
        try {
            app.configureBlocking(false)
            app.setOption(StandardSocketOptions.TCP_NODELAY, true)
            upstream.configureBlocking(false)
            upstream.setOption(StandardSocketOptions.TCP_NODELAY, true)
            // 往外连通之前不从应用那一头读。
            connection.app.key = app.register(selector, 0, connection)
            // 没有 protect() 成功就不能往外连: 这条连接会再进 VPN 网卡，再绕回这里。
            if (!protector.protect(upstream.socket())) {
                close(connection, abort = true)
                return
            }
            val done = upstream.connect(InetSocketAddress(target ?: InetAddress.getByAddress(remote), remotePort))
            connection.upstream.key = upstream.register(selector, if (done) 0 else SelectionKey.OP_CONNECT, connection)
            if (done) connected(connection)
        } catch (_: IOException) {
            close(connection, abort = true)
        } catch (_: UnresolvedAddressException) {
            close(connection, abort = true)
        } catch (_: UnsupportedAddressTypeException) {
            // 这台手机现在连不了这种地址（比如只有 IPv4 的网络上的 IPv6 地址）。
            close(connection, abort = true)
        } catch (_: SecurityException) {
            // 联网的权限中途被关掉了。
            close(connection, abort = true)
        }
    }

    private fun connected(connection: Connection) {
        // 应用那一头在等往外连通的这段时间里可能已经被从选择器上拿下来了（见 park）: 这里会重新登记。
        interest(connection, connection.app, SelectionKey.OP_READ, on = true)
        // 往外的那一头原来等的是"连通"，换成等"可读"（不是加上）。
        connection.upstream.key?.interestOps(SelectionKey.OP_READ)
    }

    /** 从 [from] 读一次，写给 [to]。[outbound]: 这是应用发出的方向。 */
    private fun pump(connection: Connection, from: Side, to: Side, outbound: Boolean) {
        // 另一头还有没写完的: 先不读（正常不会走到这里，那时这一头已经不等"可读"了）。
        if (to.pending != null) {
            interest(connection, from, SelectionKey.OP_READ, on = false)
            return
        }
        buffer.clear()
        val count = from.channel.read(buffer)
        if (count < 0) {
            from.readEnded = true
            interest(connection, from, SelectionKey.OP_READ, on = false)
            settle(from)
            finishDirection(connection, to)
            return
        }
        if (count == 0) return
        if (outbound) {
            if (connection.sniffer.result === Sniffed.NeedMore) connection.flow.sniffed(connection.sniffer.feed(buffer.array(), 0, count))
            connection.flow.addUp(count)
        } else {
            connection.flow.addDown(count)
        }
        buffer.flip()
        to.channel.write(buffer)
        if (buffer.hasRemaining()) {
            val rest = ByteBuffer.allocate(buffer.remaining())
            rest.put(buffer)
            rest.flip()
            to.pending = rest
            interest(connection, from, SelectionKey.OP_READ, on = false)
            interest(connection, to, SelectionKey.OP_WRITE, on = true)
        }
    }

    /** [to] 可以写了: 把没写完的接着写。写完了就接着从 [from] 读；[from] 已经读到头的话，把这个方向收尾。 */
    private fun flush(connection: Connection, to: Side, from: Side) {
        val rest = to.pending
        if (rest != null) {
            to.channel.write(rest)
            if (rest.hasRemaining()) return
            to.pending = null
        }
        interest(connection, to, SelectionKey.OP_WRITE, on = false)
        if (from.readEnded) finishDirection(connection, to) else interest(connection, from, SelectionKey.OP_READ, on = true)
    }

    /**
     * 往 [to] 去的这个方向没有更多字节了（另一头读到头了）。
     * 还有没写完的就等写完；写完了把 [to] 的发送方向关掉（对方看到的是正常的"说完了"）。
     * 两个方向都这样结束了，整条连接正常关闭。
     */
    private fun finishDirection(connection: Connection, to: Side) {
        if (to.pending != null) return
        to.channel.shutdownOutput()
        to.outputShut = true
        settle(to)
        val app = connection.app
        val upstream = connection.upstream
        if (app.readEnded && upstream.readEnded && app.pending == null && upstream.pending == null) close(connection, abort = false)
    }

    private fun interest(connection: Connection, side: Side, op: Int, on: Boolean) {
        val key = side.key
        if (key == null) {
            // 这一头之前从选择器上拿下来了（见 park）: 现在要它等事件，重新登记。
            if (on && !connection.closed) side.key = side.channel.register(selector, op, connection)
            return
        }
        if (!key.isValid) return
        val ops = key.interestOps()
        key.interestOps(if (on) ops or op else ops and op.inv())
    }

    /**
     * 这一头要是两个方向都结束了（读到头了，要给它的也给完了），就把它从选择器上拿下来。
     * 这条连接可能还没完（另一头还有没送完的数据），但这一头再也没有事件要等；留在选择器上的话，
     * 系统会一直把"两个方向都结束了"报上来，让选择器白醒（见类说明）。
     */
    private fun settle(side: Side) {
        if (!side.readEnded || !side.outputShut) return
        side.finished = true
        park(side)
    }

    /**
     * 把一头从选择器上拿下来: 系统不再为它叫醒选择器。套接字照常开着，照常可以写。
     * 之后要它等事件时，[interest] 重新登记。返回拿了没有（本来就不在上面是 false）。
     *
     * 拿下来要到下一次 `select()` 开头才真正生效，在那之前不能重新登记。所以只在两种时候拿:
     * 这一头再也不会等事件了（[settle]），或者这一圈的键都处理完了（[inspect]）。
     */
    private fun park(side: Side): Boolean {
        val key = side.key ?: return false
        key.cancel()
        side.key = null
        return true
    }

    private fun idle(side: Side): Boolean {
        val key = side.key ?: return true
        return key.isValid && key.interestOps() == 0
    }

    /**
     * 把不在等事件的那几头查一遍（为什么要查见类说明）。返回有没有查出事并且处理了。
     * - 出了错的: 整条连接复位关掉。
     * - 两个方向都结束了的，和问不到的: 从选择器上拿下来。两个方向都结束了的以后不再问:
     *   它该给的都给了，之后再出错也不该连累另一头还没送完的数据。
     * - 好着的: 留在选择器上。它以后出了错，选择器会再白醒一次，到时候再查。
     */
    private fun inspect(): Boolean {
        var acted = false
        for (connection in connections.toList()) {
            for (side in arrayOf(connection.app, connection.upstream)) {
                if (connection.closed) break
                if (side.finished || !idle(side)) continue
                when (conditions.of(side.channel)) {
                    SocketCondition.BROKEN -> {
                        close(connection, abort = true)
                        acted = true
                    }
                    SocketCondition.FINISHED -> {
                        side.finished = true
                        if (park(side)) acted = true
                    }
                    SocketCondition.UNKNOWN -> if (park(side)) acted = true
                    SocketCondition.OPEN -> Unit
                }
            }
        }
        return acted
    }

    /** 最后的办法（见 [EmptySelectGuard]）: 不在等事件的那几头全部从选择器上拿下来。 */
    private fun parkAllIdle() {
        for (connection in connections) {
            for (side in arrayOf(connection.app, connection.upstream)) {
                if (idle(side)) park(side)
            }
        }
    }

    /**
     * 关掉一条连接。**先把会话标成关闭中，再关套接字**，顺序不能反:
     *
     * 套接字一关，应用可以马上用同一个源端口再连同一个远端。新连接的第一个包到会话表时，
     * 看到的应该是一条"关闭中"的会话（按规则重新打开或者顶掉它）。先关套接字、后关会话的话，
     * 这中间新连接可能已经把会话重新用上了，后来的这一次"关会话"关掉的就是新连接的。
     * 关会话时带着这条连接自己的远端端口，会话已经换成别的连接时不会关错。
     *
     * 关套接字引出的包（排着队的数据、FIN 或者复位、对它们的确认）还要经过 VPN 网卡改写，
     * 会话只是标成关闭中、没有删，所以它们查得到。
     *
     * [abort]: 复位（出错时），不是正常结束。
     */
    private fun close(connection: Connection, abort: Boolean) {
        if (connection.closed) return
        connection.closed = true
        sessions.close(connection.remote, connection.sourcePort, connection.remotePort, clock())
        for (side in arrayOf(connection.upstream, connection.app)) {
            side.key?.cancel()
            if (abort) abort(side.channel) else closeQuietly(side.channel)
        }
        connections.remove(connection)
        openConnections = connections.size
        connection.flow.close()
    }

    /** 复位: 关之前把 linger 设成 0，对方收到的是复位而不是正常结束，马上知道这条路不通。 */
    private fun abort(channel: SocketChannel) {
        try {
            channel.setOption(StandardSocketOptions.SO_LINGER, 0)
        } catch (_: IOException) {
            // 已经关了，或者系统不让设: 照常关。
        } catch (_: UnsupportedOperationException) {
            // 同上。
        }
        closeQuietly(channel)
    }

    private fun shutdown() {
        for (connection in connections.toList()) close(connection, abort = true)
        closeQuietly(server)
        closeQuietly(selector)
    }

    private fun closeQuietly(closeable: Closeable) {
        try {
            closeable.close()
        } catch (_: IOException) {
            // 关不掉也没有别的可做。
        }
    }

    companion object {
        const val THREAD_NAME = "capture-proxy"

        /**
         * 同时最多这么多条连接。一台手机上所有应用同时开着的连接通常是几十到一两百条。
         * 每条占两个文件描述符，一个进程默认能开的文件描述符是几万个，这个数离它很远。
         */
        const val MAX_CONNECTIONS = 1024

        /** 还没来得及接的连接最多排这么多。 */
        private const val BACKLOG = 128

        /** 公用缓冲的大小。一次读最多这么多；读得多转发得快，但没必要比系统套接字的缓冲还大。 */
        private const val BUFFER_SIZE = 64 * 1024

        private const val JOIN_MS = 2_000L
    }
}
