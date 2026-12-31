package io.github.handsomevictor.accessmonitor.capture

import io.github.handsomevictor.accessmonitor.core.net.NatRewriter
import io.github.handsomevictor.accessmonitor.core.net.NatTable
import io.github.handsomevictor.accessmonitor.core.net.PacketHeader
import io.github.handsomevictor.accessmonitor.core.net.PacketVerdict

/**
 * 从 VPN 网卡读到的每一个包该怎么办。只做判断和改写，不碰网卡，电脑上能测。
 *
 * 记号同 `NatRewriter`: A 是 VPN 网卡的地址，R 是应用要连的远端，sp 是应用的源端口，dp 是远端端口，P 是本机代理的端口。
 *
 * - TCP，应用发出的 `A:sp → R:dp`: 连接的第一个包（SYN 置位、ACK 没有）在会话表里记一条；后面的包只查不记，
 *   查不到就丢（不让一个零散的包凭空建出一条会话）。然后改写成 `R:sp → A:P` 写回网卡，内核把它交给本机代理。
 * - TCP，代理回的 `A:P → R:sp`: 查会话表得到 dp，改写成 `R:dp → A:sp` 写回网卡，应用收到的就像是远端回的。
 * - UDP: 交给 [udp] 从另一个套接字发出去，不写回网卡。
 * - 其余的（ICMP、分片、认不出的、源地址不是网卡地址的）丢掉，只计数。
 *   ICMP 不转发: 普通应用开不了发 ICMP 的套接字，代理也替不了它；ping 在抓包期间不通。
 *
 * 只给读网卡的那一个线程用。
 */
internal class PacketRouter(
    private val nat: NatTable,
    private val tunV4: ByteArray,

    /** 网卡的 IPv6 地址。网卡上没有配 IPv6 时是 null，这时 IPv6 的包不会进来，进来了也丢。 */
    private val tunV6: ByteArray?,
    private val proxyPort: Int,
    private val udp: (buf: ByteArray, header: PacketHeader, nowMs: Long) -> Unit,
) {
    private val header = PacketHeader()

    /** 改写以后写回网卡的包数。 */
    var rewritten: Long = 0
        private set

    /** 丢掉的包数。 */
    var dropped: Long = 0
        private set

    /**
     * 处理 [buf] 开头的 [length] 个字节（一个包）。
     * 返回要写回网卡的字节数（包已经在 [buf] 里就地改写好了）；返回 0 是不用写回。
     */
    fun route(buf: ByteArray, length: Int, nowMs: Long): Int {
        if (header.parse(buf, 0, length) != PacketVerdict.OK) return drop()
        val tunAddress = (if (header.isIpv6) tunV6 else tunV4) ?: return drop()
        if (!sameBytes(buf, header.sourceAddressOffset, tunAddress)) return drop()
        if (header.isUdp) {
            udp(buf, header, nowMs)
            return 0
        }
        if (header.sourcePort == proxyPort) {
            // 代理的回包 A:P → R:sp。
            val remotePort = nat.lookupInbound(buf, header, nowMs)
            if (remotePort == NatTable.NOT_FOUND || !NatRewriter.inbound(buf, header, remotePort)) return drop()
        } else {
            // 应用发出的包 A:sp → R:dp。
            if (header.isTcpOpening) {
                val recorded = nat.recordOutbound(buf, header, nowMs)
                if (recorded != NatTable.Recorded.NEW && recorded != NatTable.Recorded.REFRESHED) return drop()
            } else if (nat.lookupOutbound(buf, header, nowMs) == NatTable.NOT_FOUND) {
                return drop()
            }
            if (!NatRewriter.outbound(buf, header, proxyPort)) return drop()
        }
        rewritten++
        return header.totalLength
    }

    private fun drop(): Int {
        dropped++
        return 0
    }

    private fun sameBytes(buf: ByteArray, at: Int, expected: ByteArray): Boolean {
        if (at < 0 || at + expected.size > buf.size) return false
        for (index in expected.indices) {
            if (buf[at + index] != expected[index]) return false
        }
        return true
    }
}
