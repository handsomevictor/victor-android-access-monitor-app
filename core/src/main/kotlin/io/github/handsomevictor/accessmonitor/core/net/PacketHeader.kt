package io.github.handsomevictor.accessmonitor.core.net

/** 解析一个 IP 包的结论。只有 [OK] 的包可以改写和转发。 */
enum class PacketVerdict {
    /** IPv4 或 IPv6 上的 TCP 或 UDP，头都完整。[PacketHeader] 的全部字段可用。 */
    OK,

    /** 连固定的 IP 头都不够长，或者给的范围不在数组里。 */
    TOO_SHORT,

    /** 版本号不是 4 也不是 6。 */
    NOT_IP,

    /** IP 头自相矛盾: IHL 小于 5、总长度比头还短、选项或扩展头排不下、扩展头太多。 */
    BAD_IP_HEADER,

    /** IP 头里写的长度比实际拿到的字节多: 包不完整。 */
    TRUNCATED,

    /** 分片（IPv4 的 MF 置位或偏移不是 0；IPv6 带分片头）。不重组，不处理。IP 层的字段可用。 */
    FRAGMENT,

    /**
     * 合法的 IP 包，但不是能处理的那几种: 上层不是 TCP 或 UDP、有跳不过去的扩展头、
     * 或者带着还没走完的源路由（这时头里的目的地址不是最终目的，改写地址会把校验和弄错）。
     * IP 层的字段可用。
     */
    UNSUPPORTED,

    /** TCP 或 UDP 的头不完整或自相矛盾: 数据偏移小于 5、UDP 长度小于 8、头伸到了包外面。 */
    BAD_TRANSPORT,
}

/** 用到的 IP 协议号。 */
object IpProtocol {
    const val HOP_BY_HOP: Int = 0
    const val TCP: Int = 6
    const val UDP: Int = 17
    const val ROUTING: Int = 43
    const val FRAGMENT: Int = 44
    const val DESTINATION_OPTIONS: Int = 60
}

/** TCP 标志位（头的第 13 个字节）。 */
object TcpFlags {
    const val FIN: Int = 0x01
    const val SYN: Int = 0x02
    const val RST: Int = 0x04
    const val PSH: Int = 0x08
    const val ACK: Int = 0x10
    const val URG: Int = 0x20
}

/**
 * 一个 IP 包的头，解析成字段。
 *
 * 可变、可重复使用: 每个经过 VPN 的包都要解析一次，所以调用方留一个实例反复 [parse]，不为每个包新建对象。
 * 地址不拷出来，只记它们在数组里的位置。所有"偏移"都是数组里的绝对下标。
 *
 * 不是线程安全的: 一个实例只给一个线程用。
 *
 * 长度的规则（和内核收包时一样）:
 * - IP 头里写的长度比拿到的字节**多**: [PacketVerdict.TRUNCATED]。
 * - 比拿到的字节**少**: 以头里写的为准，多出来的尾巴不看、不改、不算进校验和。
 * - UDP 头里的长度比 IP 负载**长**或小于 8: [PacketVerdict.BAD_TRANSPORT]；比 IP 负载短: 以 UDP 头为准。
 *
 * 解析不核对校验和（要核对用 [InternetChecksum]）: 改写用的是增量更新，原来对的还是对的，原来错的还是错的，
 * 交给收包的一端去丢。
 */
class PacketHeader {

    var verdict: PacketVerdict = PacketVerdict.TOO_SHORT
        private set

    /** 4 或 6；认不出来是 0。 */
    var version: Int = 0
        private set

    /** IP 头的第一个字节在数组里的位置。 */
    var ipOffset: Int = 0
        private set

    /** 整个包的长度（IP 头里写的）。IPv6 是 40 加负载长度。 */
    var totalLength: Int = 0
        private set

    /** 上层协议号（跳过 IPv6 扩展头之后的）。不知道是 -1。 */
    var protocol: Int = -1
        private set

    var sourceAddressOffset: Int = 0
        private set

    var destinationAddressOffset: Int = 0
        private set

    /** 4 或 16。 */
    var addressLength: Int = 0
        private set

    /** TCP 或 UDP 头的第一个字节的位置。 */
    var transportOffset: Int = 0
        private set

    /** TCP 段或 UDP 报文的长度（头加负载）。校验和算的就是这么多字节。 */
    var transportLength: Int = 0
        private set

    var sourcePort: Int = 0
        internal set

    var destinationPort: Int = 0
        internal set

    /** TCP 的标志位，见 [TcpFlags]。UDP 是 0。 */
    var tcpFlags: Int = 0
        private set

    var payloadOffset: Int = 0
        private set

    var payloadLength: Int = 0
        private set

    val isIpv6: Boolean get() = version == 6
    val isTcp: Boolean get() = protocol == IpProtocol.TCP
    val isUdp: Boolean get() = protocol == IpProtocol.UDP

    /** 连接的第一个包: SYN 置位，ACK 没有。 */
    val isTcpOpening: Boolean get() = isTcp && tcpFlags and (TcpFlags.SYN or TcpFlags.ACK) == TcpFlags.SYN

    /** 校验和字段的位置。只在 [PacketVerdict.OK] 时有意义。 */
    val checksumOffset: Int get() = transportOffset + if (isTcp) TCP_CHECKSUM_AT else UDP_CHECKSUM_AT

    /**
     * 解析 [buf] 里从 [offset] 开始、长 [length] 的一个 IP 包。任何内容都不抛异常，结论在返回值里。
     * 不是 [PacketVerdict.OK] 时哪些字段可用，见 [PacketVerdict] 各项的说明；没说可用的不要读。
     */
    fun parse(buf: ByteArray, offset: Int, length: Int): PacketVerdict {
        version = 0
        ipOffset = offset
        totalLength = 0
        protocol = -1
        sourceAddressOffset = 0
        destinationAddressOffset = 0
        addressLength = 0
        transportOffset = 0
        transportLength = 0
        sourcePort = 0
        destinationPort = 0
        tcpFlags = 0
        payloadOffset = 0
        payloadLength = 0
        verdict = parseIp(buf, offset, length)
        return verdict
    }

    private fun parseIp(buf: ByteArray, offset: Int, length: Int): PacketVerdict {
        if (!inRange(buf, offset, length) || length < 1) return PacketVerdict.TOO_SHORT
        return when (u8(buf, offset) ushr 4) {
            4 -> parseIpv4(buf, offset, length)
            6 -> parseIpv6(buf, offset, length)
            else -> PacketVerdict.NOT_IP
        }
    }

    private fun parseIpv4(buf: ByteArray, offset: Int, length: Int): PacketVerdict {
        if (length < IPV4_MIN_HEADER) return PacketVerdict.TOO_SHORT
        version = 4
        val headerLength = (u8(buf, offset) and 0x0F) * 4
        if (headerLength < IPV4_MIN_HEADER) return PacketVerdict.BAD_IP_HEADER
        val total = u16(buf, offset + 2)
        if (total < headerLength) return PacketVerdict.BAD_IP_HEADER
        if (total > length) return PacketVerdict.TRUNCATED
        totalLength = total
        protocol = u8(buf, offset + 9)
        sourceAddressOffset = offset + IPV4_SOURCE_AT
        destinationAddressOffset = offset + IPV4_SOURCE_AT + IpAddress.IPV4_LENGTH
        addressLength = IpAddress.IPV4_LENGTH
        transportOffset = offset + headerLength
        // 标志位和分片偏移: 最高位保留，0x4000 是 DF，0x2000 是 MF，低 13 位是偏移。
        if (u16(buf, offset + 6) and 0x3FFF != 0) return PacketVerdict.FRAGMENT
        if (headerLength > IPV4_MIN_HEADER) {
            val options = scanIpv4Options(buf, offset + IPV4_MIN_HEADER, offset + headerLength)
            if (options != PacketVerdict.OK) return options
        }
        return parseTransport(buf)
    }

    /**
     * 走一遍 IPv4 选项。只为两件事: 排不下的选项算头坏了；带源路由（LSRR、SSRR）的不处理，
     * 因为这时头里的目的地址只是下一站，TCP 和 UDP 的校验和却是按最终目的算的。
     */
    private fun scanIpv4Options(buf: ByteArray, start: Int, end: Int): PacketVerdict {
        var at = start
        while (at < end) {
            val type = u8(buf, at)
            if (type == IPV4_OPTION_END) return PacketVerdict.OK
            if (type == IPV4_OPTION_NOP) {
                at++
            } else {
                if (end - at < 2) return PacketVerdict.BAD_IP_HEADER
                val size = u8(buf, at + 1)
                if (size < 2 || size > end - at) return PacketVerdict.BAD_IP_HEADER
                if (type == IPV4_OPTION_LSRR || type == IPV4_OPTION_SSRR) return PacketVerdict.UNSUPPORTED
                at += size
            }
        }
        return PacketVerdict.OK
    }

    private fun parseIpv6(buf: ByteArray, offset: Int, length: Int): PacketVerdict {
        if (length < IPV6_HEADER) return PacketVerdict.TOO_SHORT
        version = 6
        // 负载长度最大 65535，不支持巨型包（负载长度写 0、真正的长度放在逐跳选项里的那种）:
        // 那种包在这里就是一个只有头的包，上层头不完整。
        val total = IPV6_HEADER + u16(buf, offset + 4)
        if (total > length) return PacketVerdict.TRUNCATED
        totalLength = total
        sourceAddressOffset = offset + IPV6_SOURCE_AT
        destinationAddressOffset = offset + IPV6_SOURCE_AT + IpAddress.IPV6_LENGTH
        addressLength = IpAddress.IPV6_LENGTH

        // 跳过逐跳选项、路由、目的选项三种扩展头。它们的格式一样: 第 1 个字节是下一个头的类型，
        // 第 2 个字节是长度（以 8 字节为单位，不含最前面的 8 字节）。
        // 每个扩展头至少 8 字节并且只往后走，所以不会绕回来；个数另外设了上限。
        var next = u8(buf, offset + 6)
        var at = offset + IPV6_HEADER
        val end = offset + total
        var skipped = 0
        while (next == IpProtocol.HOP_BY_HOP || next == IpProtocol.ROUTING || next == IpProtocol.DESTINATION_OPTIONS) {
            if (skipped == MAX_IPV6_EXTENSIONS) return PacketVerdict.BAD_IP_HEADER
            if (end - at < IPV6_EXTENSION_UNIT) return PacketVerdict.BAD_IP_HEADER
            val size = (u8(buf, at + 1) + 1) * IPV6_EXTENSION_UNIT
            if (end - at < size) return PacketVerdict.BAD_IP_HEADER
            // 路由头的"剩余段数"不是 0: 头里的目的地址只是下一站。见 scanIpv4Options 的说明。
            if (next == IpProtocol.ROUTING && u8(buf, at + 3) != 0) {
                protocol = next
                return PacketVerdict.UNSUPPORTED
            }
            next = u8(buf, at)
            at += size
            skipped++
        }
        protocol = next
        transportOffset = at
        if (next == IpProtocol.FRAGMENT) return PacketVerdict.FRAGMENT
        return parseTransport(buf)
    }

    private fun parseTransport(buf: ByteArray): PacketVerdict {
        val end = ipOffset + totalLength
        val available = end - transportOffset
        return when (protocol) {
            IpProtocol.TCP -> {
                if (available < TCP_MIN_HEADER) return PacketVerdict.BAD_TRANSPORT
                val headerLength = (u8(buf, transportOffset + 12) ushr 4) * 4
                if (headerLength < TCP_MIN_HEADER || headerLength > available) return PacketVerdict.BAD_TRANSPORT
                sourcePort = u16(buf, transportOffset)
                destinationPort = u16(buf, transportOffset + 2)
                tcpFlags = u8(buf, transportOffset + 13)
                transportLength = available
                payloadOffset = transportOffset + headerLength
                payloadLength = available - headerLength
                PacketVerdict.OK
            }
            IpProtocol.UDP -> {
                if (available < UDP_HEADER) return PacketVerdict.BAD_TRANSPORT
                val udpLength = u16(buf, transportOffset + 4)
                if (udpLength < UDP_HEADER || udpLength > available) return PacketVerdict.BAD_TRANSPORT
                sourcePort = u16(buf, transportOffset)
                destinationPort = u16(buf, transportOffset + 2)
                transportLength = udpLength
                payloadOffset = transportOffset + UDP_HEADER
                payloadLength = udpLength - UDP_HEADER
                PacketVerdict.OK
            }
            else -> PacketVerdict.UNSUPPORTED
        }
    }

    companion object {
        const val IPV4_MIN_HEADER: Int = 20
        const val IPV6_HEADER: Int = 40
        const val TCP_MIN_HEADER: Int = 20
        const val UDP_HEADER: Int = 8

        /**
         * 最多跳过这么多个扩展头。按规定每种最多出现一次（目的选项两次），合法的包到不了这个数；
         * 超过的算头坏了，不再往下走。
         */
        const val MAX_IPV6_EXTENSIONS: Int = 8

        internal const val IPV4_SOURCE_AT = 12
        internal const val IPV4_CHECKSUM_AT = 10
        internal const val IPV6_SOURCE_AT = 8
        internal const val IPV6_EXTENSION_UNIT = 8
        internal const val TCP_CHECKSUM_AT = 16
        internal const val UDP_CHECKSUM_AT = 6

        private const val IPV4_OPTION_END = 0
        private const val IPV4_OPTION_NOP = 1
        private const val IPV4_OPTION_LSRR = 131
        private const val IPV4_OPTION_SSRR = 137
    }
}
