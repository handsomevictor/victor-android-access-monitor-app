package io.github.handsomevictor.accessmonitor.core.net

/**
 * 配给 VPN 的"虚拟"域名服务器地址，和发给它的流量怎么办。
 *
 * **为什么是虚拟的。** VPN 的域名服务器是建 VPN 时写进去的，之后改不了（要改只能重建 VPN）。
 * 写进去的要是当时底下那张网自己的服务器，底下的网一换（Wi-Fi 换成移动网络、换一个 Wi-Fi），
 * 查询还是发往原来那个地址；那常常是路由器的私有地址，从新的网到不了，所有应用都解析不了域名。
 * 所以写进 VPN 的是一个固定的、只在 VPN 里有意义的地址；发给它的查询进了 VPN 网卡以后，
 * 由转发的一方在往外接的那一刻换成"现在底下那张网的服务器"。应答仍然以虚拟地址的名义回给应用，
 * 应用和系统的解析服务看不出区别。
 *
 * **哪些流量转发。** 虚拟地址上只有域名服务:
 * - UDP 的 [plainPort]（53）: 明文查询。
 * - TCP 的 [plainPort]（53，应答太长时改用 TCP 的明文查询）和 [tlsPort]（853，加密的查询）。
 *   加密的查询照样转给真实服务器的同一个端口: 真实的服务器不支持时连接失败，系统自己退回明文查询。
 * - 别的端口上没有东西，按接不通处理（[Verdict.REFUSE]），不往外发: 虚拟地址在真实的网络上不存在。
 *
 * 这个类只回答"这个目的地址和端口归不归虚拟服务器管"，和"给了几个真实的服务器选哪个"（[pick]）。
 * 现在底下那张网是谁、怎么往外接，在调用的一方。
 *
 * 不可变，线程安全。判断直接在调用方的数组上按偏移做，不建对象。
 */
class VirtualDns(
    ipv4: ByteArray,

    /** VPN 网卡上没有配 IPv6 时是 null: 这时 IPv6 的包不会进来，IPv6 的地址都不算虚拟地址。 */
    ipv6: ByteArray?,

    /** 明文查询的端口。只有测试会换（电脑上绑不了 53 端口）。 */
    private val plainPort: Int = DNS_PORT,

    /** 加密查询的端口。只有测试会换。 */
    private val tlsPort: Int = DNS_OVER_TLS_PORT,
) {
    private val v4: ByteArray = ipv4.copyOf()
    private val v6: ByteArray? = ipv6?.copyOf()

    init {
        require(v4.size == IpAddress.IPV4_LENGTH) { "IPv4 地址必须是 4 个字节" }
        require(v6 == null || v6.size == IpAddress.IPV6_LENGTH) { "IPv6 地址必须是 16 个字节" }
    }

    /** 发给一个目的地址和端口的流量怎么办。 */
    enum class Verdict {
        /** 目的地址不是虚拟地址: 不归这里管，照原样转发。 */
        NOT_VIRTUAL,

        /** 发给虚拟服务器的域名查询: 往外接时换成现在底下那张网的服务器，端口不变。 */
        FORWARD,

        /** 发给虚拟地址的别的端口: 那里没有东西，按接不通处理，不往外发。 */
        REFUSE,
    }

    /** [buf] 里从 [offset] 起的 [length] 个字节是不是虚拟地址。长度不对、范围不在数组里都不是。 */
    fun isVirtual(buf: ByteArray, offset: Int = 0, length: Int = buf.size - offset): Boolean {
        val expected = when (length) {
            IpAddress.IPV4_LENGTH -> v4
            IpAddress.IPV6_LENGTH -> v6 ?: return false
            else -> return false
        }
        if (!inRange(buf, offset, length)) return false
        for (index in expected.indices) {
            if (buf[offset + index] != expected[index]) return false
        }
        return true
    }

    /** 一个 UDP 包: 目的地址在 [buf] 的 [addressOffset] 起 [addressLength] 个字节，目的端口是 [port]。 */
    fun udp(buf: ByteArray, addressOffset: Int, addressLength: Int, port: Int): Verdict = when {
        !isVirtual(buf, addressOffset, addressLength) -> Verdict.NOT_VIRTUAL
        port == plainPort -> Verdict.FORWARD
        else -> Verdict.REFUSE
    }

    /** 一条 TCP 连接: 应用要连的地址是 [address]（4 个或 16 个字节），端口是 [port]。 */
    fun tcp(address: ByteArray, port: Int): Verdict = when {
        !isVirtual(address) -> Verdict.NOT_VIRTUAL
        port == plainPort || port == tlsPort -> Verdict.FORWARD
        else -> Verdict.REFUSE
    }

    companion object {
        /** 明文域名查询的端口。 */
        const val DNS_PORT: Int = 53

        /** 加密域名查询（DNS over TLS）的端口。 */
        const val DNS_OVER_TLS_PORT: Int = 853

        /**
         * 底下那张网给了 [servers] 这几个域名服务器（按它给的顺序），往外接时用哪一个。一个都没给是 null。
         *
         * - 这张网有 IPv4（[ipv4Usable]）: 用第一个 IPv4 的服务器。
         * - 没有 IPv4 的服务器可用，这张网有 IPv6（[ipv6Usable]）: 用第一个 IPv6 的。
         * - 还是没有（给的服务器的地址族，都不是确定能用的那种）: 拿第一个试。连不上和把查询丢掉是一个结果，
         *   连得上（比如系统在只有 IPv6 的网上另外提供了 IPv4 的通路）就赚到了。
         *
         * 只选一个，不在几个之间轮换、也不因为没有应答换下一个: 发查询的一方（应用、系统的解析服务）自己会重发，
         * 重发时底下的网要是已经换了，调用方再选一次，自然用上新的。
         *
         * [isIpv6] 说一个服务器是不是 IPv6 的地址。写成这样是为了让调用方可以拿系统给的地址对象直接来选
         * （IPv6 的本地链路地址带着"从哪个网卡走"，换成只有字节的表示会丢掉）。
         */
        fun <T : Any> pick(servers: List<T>, ipv4Usable: Boolean, ipv6Usable: Boolean, isIpv6: (T) -> Boolean): T? {
            if (ipv4Usable) servers.firstOrNull { !isIpv6(it) }?.let { return it }
            if (ipv6Usable) servers.firstOrNull { isIpv6(it) }?.let { return it }
            return servers.firstOrNull()
        }
    }
}
