package io.github.handsomevictor.accessmonitor.capture

import io.github.handsomevictor.accessmonitor.core.net.VirtualDns
import java.net.InetAddress

/**
 * 现在底下那张网（不是 VPN 的那张）的域名服务器: 发给虚拟地址的查询往外接时去的地方。
 *
 * [network] 是系统给那张网的编号。它也算在"相等"里: 两张网可以用同一个服务器地址（公共的域名服务器），
 * 但替应用发查询的套接字是连在旧的那张网上的，网换了就不能接着用，要看得出来"这已经是另一张网了"。
 */
internal data class DnsUpstream(val address: InetAddress, val network: Long)

/** 问一下现在的 [DnsUpstream]。现在没有任何底下的网（飞行模式、刚断开还没连上别的）是 null。转发的线程每次要用时问，不等。 */
internal fun interface DnsUpstreamSource {
    fun current(): DnsUpstream?
}

/**
 * 转发的两处（TCP 代理、UDP 转发）处理"发给虚拟域名服务器的流量"要用的两样东西:
 * 哪个地址和端口归它管（[virtual]），往外接时换成谁（[upstream]）。为什么要有虚拟地址见 [VirtualDns]。
 */
internal class DnsRedirect(val virtual: VirtualDns, val upstream: DnsUpstreamSource)
