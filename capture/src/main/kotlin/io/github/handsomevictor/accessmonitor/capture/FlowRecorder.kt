package io.github.handsomevictor.accessmonitor.capture

import io.github.handsomevictor.accessmonitor.core.net.FlowMerge
import io.github.handsomevictor.accessmonitor.core.net.FlowProtocol
import io.github.handsomevictor.accessmonitor.core.net.FlowSample
import io.github.handsomevictor.accessmonitor.core.net.HostSource
import io.github.handsomevictor.accessmonitor.core.net.IpAddress
import io.github.handsomevictor.accessmonitor.core.net.IpProtocol
import io.github.handsomevictor.accessmonitor.core.net.MergedFlow
import io.github.handsomevictor.accessmonitor.core.net.Sniffed
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicLong

/** 转发的两处（TCP 代理、UDP 转发）每接到一条新的流，就来这里登记。 */
internal fun interface FlowSink {
    /**
     * 登记一条新的流: 应用从源端口 [sourcePort] 连到 [remote]（4 个或 16 个字节）的 [remotePort]。
     * 返回的 [LiveFlow] 由调用方往上记字节数，结束时调 [LiveFlow.close]。
     *
     * [recorded] 是记录里写的远端地址: 实际转发到的那个地址。平时它就是 [remote]。
     * 只有发给虚拟域名服务器的流量不一样（见 [DnsRedirect]）: 应用连的是虚拟地址，转发到的是底下那张网真实的服务器，
     * 记录里写真实的那个（虚拟地址在手机上别处看不到，写进记录没有意义）。问系统"这条连接是谁的"仍然用 [remote]:
     * 应用那一头的套接字连的是它。两个地址的地址族可以不一样。
     */
    fun opened(protocol: FlowProtocol, remote: ByteArray, sourcePort: Int, remotePort: Int, recorded: ByteArray): LiveFlow
}

/**
 * 一条正在转发的流: 谁的、连到哪、收发了多少。**没有任何内容**: 转发的字节只数个数，不留。
 *
 * 几个线程各写各的字段: 转发的线程记字节数和域名，查归属的线程写归属。汇总的一方（[FlowRecorder.collect]）只读。
 */
internal class LiveFlow internal constructor(
    val protocol: FlowProtocol,
    val remote: IpAddress,
    val remotePort: Int,

    /** 开始的时间，墙上的时间。 */
    val openedAtWallMs: Long,

    /** 开始的时间，开机以来的毫秒数。 */
    val openedAtMs: Long,

    /** 这条流会不会自己说域名。TCP 会（TLS 握手、明文 HTTP 的 Host）；UDP 不会，一开始就算"说完了"。 */
    sniffable: Boolean,
    private val recorder: FlowRecorder,
) : UidSource {

    private val up = AtomicLong()
    private val down = AtomicLong()

    @Volatile
    private var lastActiveWallMs: Long = openedAtWallMs

    /** 归属。还没查到是 null。 */
    @Volatile
    var owner: Owner? = null
        private set

    /** 连接自己说的域名。还没看出来是 [Sniffed.NeedMore]。 */
    @Volatile
    var sniffed: Sniffed = if (sniffable) Sniffed.NeedMore else Sniffed.NotMatched
        private set

    @Volatile
    var closed: Boolean = false
        private set

    val bytesUp: Long get() = up.get()
    val bytesDown: Long get() = down.get()
    val lastActiveAtWallMs: Long get() = lastActiveWallMs

    // 下面几个只有汇总的一方用，都在 FlowRecorder 的锁里。
    internal var frozen: FrozenKey? = null
    internal var reportedUp: Long = 0
    internal var reportedDown: Long = 0
    internal var reported: Boolean = false

    /** 应用发出了 [bytes] 个字节。 */
    fun addUp(bytes: Int) {
        up.addAndGet(bytes.toLong())
        active()
    }

    /** 应用收到了 [bytes] 个字节。 */
    fun addDown(bytes: Int) {
        down.addAndGet(bytes.toLong())
        active()
    }

    /** 嗅探有了新的结论。 */
    fun sniffed(result: Sniffed) {
        sniffed = result
    }

    /** 查归属的线程: 查完了（查不到也算查完）。 */
    fun ownerFound(found: Owner) {
        owner = found
    }

    /** 这条流结束了。可以重复调。 */
    fun close() {
        if (closed) return
        closed = true
        recorder.touched()
    }

    override fun currentUid(): Int = owner?.uid ?: FlowRecorder.UNKNOWN_UID

    private fun active() {
        lastActiveWallMs = maxOf(lastActiveWallMs, recorder.wallNow())
        recorder.touched()
    }
}

/** 一条流定下来的那几项: 之后上报的每一份都用它们，不再变。 */
internal class FrozenKey(val uid: Int, val packageName: String?, val host: String?, val hostSource: HostSource)

/**
 * 把正在转发的流汇总成要写进数据库的行。
 *
 * **只在内存里攒，隔一小段写一次。** 每条流的字节数由转发的线程直接加在 [LiveFlow] 上，不是每个包发一个事件。
 * 要写库的时候（[collect]）把每条流自上一次以来新增的量取出来，用 [FlowMerge] 合成行。
 * 一条流第一次上报时算一条连接，之后只补报新增的字节数（[FlowSample.connections] 是 0），次数不会重复算。
 * 所以长时间开着的连接也是边抓边写的，进程中途被结束时最多丢最后一小段。
 *
 * **什么时候写。** 事件驱动，不定时:
 * - 有了新的东西（新的字节、有流结束）并且之前是"没有要写的"，就记下现在的时间，并通过 [onDirty] 叫醒读网卡的线程。
 * - 读网卡的线程据此把这一次的等待定成最多 [flushDelayMs]，到时间就要一次 [collect]。
 * - 没有流量时没有要写的，谁都不会醒。
 *
 * **先定型，再上报。** 一行的键里有 UID、包名和域名（见 [FlowMerge]）。一条流刚开始时这几项还不知道
 * （归属在另一个线程上查，域名要等应用发出头几个包）。这时就上报的话，同一条连接会先记成"不知道是谁、没有域名"的一行，
 * 后来又记成另一行。所以一条流要等这几项都有了结论才第一次上报，之后键不再变:
 * - 归属查完了，并且域名有了结论（嗅探说完了）；
 * - 或者流已经结束；
 * - 或者开了超过 [settleMs] 还没等到（比如服务器先说话的协议，应用一直不发东西）: 不再等，按现在知道的定。
 * 定型以后才看出来的域名不用（那会改键）。
 *
 * **域名。** 连接自己说的（TLS 握手、明文 HTTP 的 Host）优先。没有的话问 [DnsCache]: 这个地址是不是这次抓包里
 * 某次域名查询的结果，是的话记成"由域名查询推断"（[HostSource.DNS]）。都没有就只有地址。
 *
 * 线程安全。[collect] 可以在任何线程上调，但同一时间只应有一个线程在调。
 */
internal class FlowRecorder(
    private val wallClock: () -> Long,
    private val clock: () -> Long,
    private val dns: DnsCache,
    private val tunV4: ByteArray,
    private val tunV6: ByteArray?,
    private val owners: OwnerQueue,
    private val onDirty: () -> Unit = {},
    private val flushDelayMs: Long = FLUSH_DELAY_MS,
    private val settleMs: Long = SETTLE_MS,
) : FlowSink {

    private val lock = Any()
    private val live = LinkedHashSet<LiveFlow>()

    // 从什么时候起有东西等着写。NOT_DIRTY 是没有。
    private val dirtySinceMs = AtomicLong(NOT_DIRTY)

    /** 现在登记着几条流（包括已经结束、还没汇总的）。 */
    val liveCount: Int get() = synchronized(lock) { live.size }

    /** 登记一条记录里的地址就是应用连的那个地址的流（绝大多数的流）。 */
    fun opened(protocol: FlowProtocol, remote: ByteArray, sourcePort: Int, remotePort: Int): LiveFlow =
        opened(protocol, remote, sourcePort, remotePort, remote)

    override fun opened(protocol: FlowProtocol, remote: ByteArray, sourcePort: Int, remotePort: Int, recorded: ByteArray): LiveFlow {
        val connected = requireNotNull(IpAddress.of(remote)) { "地址必须是 4 个或 16 个字节" }
        val address = requireNotNull(IpAddress.of(recorded)) { "地址必须是 4 个或 16 个字节" }
        val flow = LiveFlow(
            protocol = protocol,
            remote = address,
            remotePort = remotePort,
            openedAtWallMs = wallClock(),
            openedAtMs = clock(),
            sniffable = protocol == FlowProtocol.TCP,
            recorder = this,
        )
        synchronized(lock) { live.add(flow) }
        // 本机一头的地址按应用连的那个地址的地址族取: 系统记着的那条连接是应用和它之间的。
        val local = if (connected.isIpv6) tunV6 else tunV4
        if (local == null) {
            // 网卡上没有配这种地址，这种流本来不该出现: 没有可以拿去问系统的本机地址。
            flow.ownerFound(Owner.UNKNOWN)
        } else {
            owners.resolve(
                flow,
                if (protocol == FlowProtocol.TCP) IpProtocol.TCP else IpProtocol.UDP,
                InetSocketAddress(InetAddress.getByAddress(local), sourcePort),
                InetSocketAddress(InetAddress.getByAddress(remote), remotePort),
            )
        }
        // 一条连接哪怕一个字节都没发，也要记一次。
        touched()
        return flow
    }

    internal fun wallNow(): Long = wallClock()

    /** 有新的东西要写了。之前没有的话，记下现在的时间并叫醒读网卡的线程。 */
    internal fun touched() {
        if (dirtySinceMs.get() != NOT_DIRTY) return
        if (dirtySinceMs.compareAndSet(NOT_DIRTY, clock())) onDirty()
    }

    /** 等着写的这一批什么时候该写。没有要写的是 [LoopSchedule.NOTHING_DUE]。 */
    fun flushDueAtMs(): Long {
        val since = dirtySinceMs.get()
        return if (since == NOT_DIRTY) LoopSchedule.NOTHING_DUE else since + flushDelayMs
    }

    /**
     * 把每条定了型的流自上一次以来新增的量取出来，合成行。没有新东西时返回空。
     *
     * [final] 为 true（抓包结束时）: 不再等，每条流都按现在知道的定型，全部取完。
     */
    fun collect(final: Boolean): List<MergedFlow> {
        // 先把"有东西要写"清掉，再读数: 读数的过程中又来的新字节会重新标上，不会漏到下一批之后。
        dirtySinceMs.set(NOT_DIRTY)
        val samples = ArrayList<FlowSample>()
        var waiting = false
        synchronized(lock) {
            val now = clock()
            val each = live.iterator()
            while (each.hasNext()) {
                val flow = each.next()
                // 先读"结束了没有"，再读字节数: 结束是在最后一个字节记上以后才标的，这样结束的流不会漏掉最后几个字节。
                val closed = flow.closed
                var key = flow.frozen
                if (key == null) {
                    if (!final && !closed && !settled(flow, now)) {
                        waiting = true
                        continue
                    }
                    key = freeze(flow)
                    flow.frozen = key
                }
                val up = flow.bytesUp
                val down = flow.bytesDown
                val first = !flow.reported
                if (first || up != flow.reportedUp || down != flow.reportedDown) {
                    samples += FlowSample(
                        uid = key.uid,
                        packageName = key.packageName,
                        protocol = flow.protocol,
                        remoteAddress = flow.remote,
                        remotePort = flow.remotePort,
                        host = key.host,
                        hostSource = key.hostSource,
                        bytesUp = up - flow.reportedUp,
                        bytesDown = down - flow.reportedDown,
                        firstSeen = flow.openedAtWallMs,
                        // 墙上的时间被往回调过时，结束也不早于开始。
                        lastSeen = maxOf(flow.openedAtWallMs, flow.lastActiveAtWallMs),
                        connections = if (first) 1 else 0,
                    )
                    flow.reported = true
                    flow.reportedUp = up
                    flow.reportedDown = down
                }
                if (closed) each.remove()
            }
        }
        // 还有没定型的: 过一会儿再来一次，不等下一个包。
        if (waiting && !final) touched()
        return FlowMerge.merge(samples)
    }

    private fun settled(flow: LiveFlow, now: Long): Boolean =
        (flow.owner != null && flow.sniffed !== Sniffed.NeedMore) || now - flow.openedAtMs >= settleMs

    private fun freeze(flow: LiveFlow): FrozenKey {
        val owner = flow.owner ?: Owner.UNKNOWN
        val said = flow.sniffed
        if (said is Sniffed.Found) return FrozenKey(owner.uid, owner.packageName, said.host, said.source)
        val inferred = dns.nameFor(flow.remote, owner.uid)
        return if (inferred == null) {
            FrozenKey(owner.uid, owner.packageName, null, HostSource.NONE)
        } else {
            FrozenKey(owner.uid, owner.packageName, inferred, HostSource.DNS)
        }
    }

    companion object {
        /** 归属查不到时记的 UID。和数据库里"查不到"的写法一样。 */
        const val UNKNOWN_UID: Int = -1

        /**
         * 有了新的东西以后，最多攒这么久就写一次库。
         * 短了写得太勤（每次写都是一次数据库事务）；长了进程中途被结束时丢得多。
         */
        const val FLUSH_DELAY_MS: Long = 5_000

        /** 一条流最多等这么久定型。正常的连接几十毫秒里归属和域名就都有了，等这么久的是应用一直不发东西的。 */
        const val SETTLE_MS: Long = 10_000

        private const val NOT_DIRTY = Long.MIN_VALUE
    }
}
