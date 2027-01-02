package io.github.handsomevictor.accessmonitor.capture

import io.github.handsomevictor.accessmonitor.core.net.NatTable
import java.io.FileDescriptor

/**
 * 一次抓包里转发用的全部东西，和它们之间的接线。
 *
 * 线程（都只在抓包期间存在，没有事的时候都睡着，不定时醒来）:
 * - `capture-tun`（[TunLoop]）: 读 VPN 网卡，改写 TCP 的包写回去，把 UDP 的包交给 [UdpRelay]；也是唯一看时间的地方。
 * - `capture-proxy`（[TcpProxy]）: 本机代理，所有 TCP 连接在一个选择器上。
 * - `capture-udp`（[UdpRelay]）: 收 UDP 的回包，写回网卡。
 * - `capture-owner`（[OwnerResolver]）: 问系统每条连接属于哪个应用。
 *
 * 数据怎么流: 包 → [PacketRouter] → 会话表（[NatTable]）→ 代理或 UDP 转发 → 每条流一个 [LiveFlow] 记字节数
 * → [FlowRecorder] 隔一小段汇总成行 → 调用方写进数据库。
 *
 * 发给虚拟域名服务器的流量（[DnsRedirect]）在代理和 UDP 转发往外接的那一步换成底下那张网真实的服务器；
 * 包的改写和会话表不知道这件事，在它们眼里远端就是虚拟地址。
 */
internal class CaptureEngine(
    tun: FileDescriptor,
    tunV4: ByteArray,
    tunV6: ByteArray?,

    /** 配给 VPN 的虚拟域名服务器地址，和发给它的流量往外接时换成谁。 */
    redirect: DnsRedirect,
    protector: SocketProtector,
    ownerLookup: OwnerLookup,
    packagesOf: (Int) -> List<String>,
    deadline: CaptureDeadline,
    wallClock: () -> Long,
    clock: () -> Long,
    events: Events,
) {
    interface Events {
        fun onDeadline()
        fun onFlushDue()
        fun onTunnelBroken()
    }

    private val nat = NatTable()
    private val dns = DnsCache()
    private val owners = OwnerResolver(ownerLookup, packagesOf)

    // 读网卡的线程建好以后才有；在那之前没有流，也就没有谁要叫醒它。
    @Volatile
    private var loop: TunLoop? = null

    val recorder = FlowRecorder(wallClock, clock, dns, tunV4, tunV6, owners, onDirty = { loop?.nudge() })
    private val proxy = TcpProxy(NatSessions(nat), protector, recorder, clock, redirect = redirect, conditions = PolledConditions)
    private val udp: UdpRelay
    private val tunLoop: TunLoop

    init {
        val schedule = LoopSchedule(deadline, recorder::flushDueAtMs)
        // UDP 的回包要往网卡写，写的人是读网卡的那个对象；它又要把 UDP 的包交给转发。所以转发这一头晚一步接上。
        var relay: UdpRelay? = null
        val router = PacketRouter(nat, tunV4, tunV6, proxy.port) { buf, header, now -> relay?.send(buf, header, now) }
        try {
            tunLoop = TunLoop(
                tun, router, schedule, clock,
                object : TunLoop.Events {
                    override fun onDeadline() = events.onDeadline()
                    override fun onFlushDue() = events.onFlushDue()
                    override fun onTunnelBroken() = events.onTunnelBroken()
                    override fun onHousekeeping(nowMs: Long) {
                        nat.expire(nowMs)
                        relay?.expire(nowMs)
                        // 顺手让代理把不在等事件的连接查一遍: 已经复位的不留着占名额。
                        proxy.sweep()
                    }
                },
            )
            udp = UdpRelay(protector, recorder, dns, tunLoop, clock, redirect = redirect)
        } catch (e: Exception) {
            // 后面的没建起来: 把已经开了端口的代理关掉再报错。
            proxy.close()
            throw e
        }
        relay = udp
        loop = tunLoop
    }

    fun start() {
        proxy.start()
        udp.start()
        tunLoop.start()
    }

    /** 让读网卡的线程马上重新看一遍时间（屏幕亮了的时候）。 */
    fun nudge() = tunLoop.nudge()

    /** 第一步: 停下读网卡的线程。之后调用方关网卡（VPN 随之断开），再调 [stopForwarding]。 */
    fun stopReading() = tunLoop.stop()

    /** 第二步: 关掉代理、UDP 转发和查归属的线程。之后 [recorder] 里的数不再变，可以做最后一次汇总。 */
    fun stopForwarding() {
        proxy.close()
        udp.close()
        owners.close()
        nat.clear()
    }
}
