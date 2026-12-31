package io.github.handsomevictor.accessmonitor.core.net

/**
 * 包的字节和 [Packet] 之间的互转，以及直接往数组里写一个 UDP 包。
 *
 * - [encode]、[decode]: 给测试和少量要自己构造的包用，会建对象。
 * - [writeUdp]: 给转发 UDP 回包用（每个回包都要现造一个 IP 包），直接写进调用方的数组，不建对象。
 */
object PacketCodec {

    /** 把 [packet] 写成字节。长度、协议号、校验和都在这里算。 */
    fun encode(packet: Packet): ByteArray {
        val ip = packet.ip
        val transport = packet.transport
        val protocol = if (transport is TcpLayer) IpProtocol.TCP else IpProtocol.UDP
        val rest = lengthAfterFixedHeader(packet)
        val out: ByteArray
        val transportAt: Int
        val addressesAt: Int
        when (ip) {
            is Ipv4Layer -> {
                out = ByteArray(PacketHeader.IPV4_MIN_HEADER + rest)
                transportAt = PacketHeader.IPV4_MIN_HEADER + ip.options.size
                addressesAt = PacketHeader.IPV4_SOURCE_AT
                out[0] = (0x40 or (transportAt / 4)).toByte()
                out[1] = ip.typeOfService.toByte()
                putU16(out, 2, out.size)
                putU16(out, 4, ip.identification)
                putU16(out, 6, if (ip.dontFragment) IPV4_DONT_FRAGMENT else 0)
                out[8] = ip.timeToLive.toByte()
                out[9] = protocol.toByte()
                ip.source.copyInto(out, addressesAt)
                ip.destination.copyInto(out, addressesAt + IpAddress.IPV4_LENGTH)
                ip.options.copyInto(out, PacketHeader.IPV4_MIN_HEADER)
                putU16(out, PacketHeader.IPV4_CHECKSUM_AT, InternetChecksum.of(out, 0, transportAt))
            }
            is Ipv6Layer -> {
                out = ByteArray(PacketHeader.IPV6_HEADER + rest)
                addressesAt = PacketHeader.IPV6_SOURCE_AT
                writeIpv6Start(out, 0, ip.trafficClass, ip.flowLabel)
                putU16(out, 4, rest)
                out[7] = ip.hopLimit.toByte()
                ip.source.copyInto(out, addressesAt)
                ip.destination.copyInto(out, addressesAt + IpAddress.IPV6_LENGTH)
                // 每个头里写的是"下一个头"的类型: 固定头写第一个扩展头的，最后一个扩展头写 TCP 或 UDP。
                var at = PacketHeader.IPV6_HEADER
                out[6] = (ip.extensions.firstOrNull()?.type ?: protocol).toByte()
                for ((index, extension) in ip.extensions.withIndex()) {
                    out[at] = (ip.extensions.getOrNull(index + 1)?.type ?: protocol).toByte()
                    out[at + 1] = ((extension.body.size + 2) / PacketHeader.IPV6_EXTENSION_UNIT - 1).toByte()
                    extension.body.copyInto(out, at + 2)
                    at += extension.body.size + 2
                }
                transportAt = at
            }
        }

        val transportLength = out.size - transportAt
        putU16(out, transportAt, transport.sourcePort)
        putU16(out, transportAt + 2, transport.destinationPort)
        var checksummed = true
        when (transport) {
            is TcpLayer -> {
                val headerLength = PacketHeader.TCP_MIN_HEADER + transport.options.size
                putU32(out, transportAt + 4, transport.sequence)
                putU32(out, transportAt + 8, transport.acknowledgment)
                out[transportAt + 12] = ((headerLength / 4) shl 4).toByte()
                out[transportAt + 13] = transport.flags.toByte()
                putU16(out, transportAt + 14, transport.window)
                putU16(out, transportAt + 18, transport.urgentPointer)
                transport.options.copyInto(out, transportAt + PacketHeader.TCP_MIN_HEADER)
                transport.payload.copyInto(out, transportAt + headerLength)
            }
            is UdpLayer -> {
                putU16(out, transportAt + 4, transportLength)
                transport.payload.copyInto(out, transportAt + PacketHeader.UDP_HEADER)
                checksummed = transport.checksummed
            }
        }
        if (checksummed) {
            val field = transportAt + if (protocol == IpProtocol.TCP) PacketHeader.TCP_CHECKSUM_AT else PacketHeader.UDP_CHECKSUM_AT
            putU16(out, field, InternetChecksum.transport(out, addressesAt, ip.source.size, protocol, transportAt, transportLength))
        }
        return out
    }

    /**
     * 把字节读成 [Packet]。不是 [PacketVerdict.OK] 的包返回 null。任何内容都不抛异常。
     *
     * 读出来的只有 [Packet] 表示得了的东西。这几样会丢掉: IPv4 的保留标志位、TCP 头里保留的 4 位、
     * 写错的校验和（[Packet] 不存校验和）、长度字段之外多出来的尾巴。
     * 所以"字节 → [Packet] → 字节"不保证和原来一样；"[Packet] → 字节 → [Packet]"保证一样。
     */
    fun decode(buf: ByteArray, offset: Int = 0, length: Int = buf.size - offset): Packet? {
        val header = PacketHeader()
        if (header.parse(buf, offset, length) != PacketVerdict.OK) return null
        val source = IpAddress.of(buf, header.sourceAddressOffset, header.addressLength) ?: return null
        val destination = IpAddress.of(buf, header.destinationAddressOffset, header.addressLength) ?: return null
        val at = header.ipOffset
        val ip: IpLayer = if (header.isIpv6) {
            val extensions = ArrayList<Ipv6Extension>()
            var next = u8(buf, at + 6)
            var extensionAt = at + PacketHeader.IPV6_HEADER
            // 解析已经确认过这些扩展头都排得下，这里照着再走一遍。
            while (extensionAt < header.transportOffset) {
                val size = (u8(buf, extensionAt + 1) + 1) * PacketHeader.IPV6_EXTENSION_UNIT
                extensions += Ipv6Extension(next, Octets.of(buf, extensionAt + 2, size - 2))
                next = u8(buf, extensionAt)
                extensionAt += size
            }
            Ipv6Layer(
                source = source,
                destination = destination,
                trafficClass = ((u8(buf, at) and 0x0F) shl 4) or (u8(buf, at + 1) ushr 4),
                flowLabel = ((u8(buf, at + 1) and 0x0F) shl 16) or u16(buf, at + 2),
                hopLimit = u8(buf, at + 7),
                extensions = extensions,
            )
        } else {
            Ipv4Layer(
                source = source,
                destination = destination,
                typeOfService = u8(buf, at + 1),
                identification = u16(buf, at + 4),
                dontFragment = u16(buf, at + 6) and IPV4_DONT_FRAGMENT != 0,
                timeToLive = u8(buf, at + 8),
                options = Octets.of(buf, at + PacketHeader.IPV4_MIN_HEADER, header.transportOffset - at - PacketHeader.IPV4_MIN_HEADER),
            )
        }
        val payload = Octets.of(buf, header.payloadOffset, header.payloadLength)
        val transportAt = header.transportOffset
        val transport: TransportLayer = if (header.isTcp) {
            TcpLayer(
                sourcePort = header.sourcePort,
                destinationPort = header.destinationPort,
                sequence = u32(buf, transportAt + 4),
                acknowledgment = u32(buf, transportAt + 8),
                flags = header.tcpFlags,
                window = u16(buf, transportAt + 14),
                urgentPointer = u16(buf, transportAt + 18),
                options = Octets.of(buf, transportAt + PacketHeader.TCP_MIN_HEADER, header.payloadOffset - transportAt - PacketHeader.TCP_MIN_HEADER),
                payload = payload,
            )
        } else {
            UdpLayer(
                sourcePort = header.sourcePort,
                destinationPort = header.destinationPort,
                payload = payload,
                // IPv6 上的 0 是不合法的包；表示不了，按"有校验和"读（重新构造时会算一个对的）。
                checksummed = header.isIpv6 || u16(buf, header.checksumOffset) != 0,
            )
        }
        return Packet(ip, transport)
    }

    /**
     * 直接往 [out] 的 [outOffset] 处写一个 UDP 包（IP 头、UDP 头、负载、校验和），返回写了多少字节。
     *
     * 地址从 [source] 的 [sourceOffset]、[destination] 的 [destinationOffset] 读，
     * [addressLength] 是 4（写 IPv4 头）或 16（写 IPv6 头）。负载从 [payload] 拷进来。
     * IP 头用最普通的写法: 没有选项和扩展头，IPv4 置 DF、标识为 0，生存时间 64。
     *
     * 排不下、参数不对（地址长度、端口、范围、负载太长）时什么都不写，返回 -1。
     * [out] 和 [payload] 可以是同一个数组，只要两段不重叠。
     */
    fun writeUdp(
        out: ByteArray,
        outOffset: Int,
        source: ByteArray,
        sourceOffset: Int,
        destination: ByteArray,
        destinationOffset: Int,
        addressLength: Int,
        sourcePort: Int,
        destinationPort: Int,
        payload: ByteArray,
        payloadOffset: Int,
        payloadLength: Int,
    ): Int {
        val ipv6 = addressLength == IpAddress.IPV6_LENGTH
        if (!ipv6 && addressLength != IpAddress.IPV4_LENGTH) return -1
        if (sourcePort !in 0..0xFFFF || destinationPort !in 0..0xFFFF) return -1
        if (!inRange(source, sourceOffset, addressLength) || !inRange(destination, destinationOffset, addressLength)) return -1
        if (!inRange(payload, payloadOffset, payloadLength)) return -1
        val ipHeader = if (ipv6) PacketHeader.IPV6_HEADER else PacketHeader.IPV4_MIN_HEADER
        val udpLength = PacketHeader.UDP_HEADER + payloadLength
        // IPv4 的总长度和 IPv6 的负载长度都只有 16 位。
        val limit = if (ipv6) 0xFFFF else 0xFFFF - ipHeader
        if (udpLength > limit) return -1
        val total = ipHeader + udpLength
        if (!inRange(out, outOffset, total)) return -1

        val addressesAt: Int
        if (ipv6) {
            addressesAt = outOffset + PacketHeader.IPV6_SOURCE_AT
            writeIpv6Start(out, outOffset, 0, 0)
            putU16(out, outOffset + 4, udpLength)
            out[outOffset + 6] = IpProtocol.UDP.toByte()
            out[outOffset + 7] = DEFAULT_HOP_LIMIT.toByte()
        } else {
            addressesAt = outOffset + PacketHeader.IPV4_SOURCE_AT
            out[outOffset] = 0x45
            out[outOffset + 1] = 0
            putU16(out, outOffset + 2, total)
            putU16(out, outOffset + 4, 0)
            putU16(out, outOffset + 6, IPV4_DONT_FRAGMENT)
            out[outOffset + 8] = DEFAULT_HOP_LIMIT.toByte()
            out[outOffset + 9] = IpProtocol.UDP.toByte()
            putU16(out, outOffset + PacketHeader.IPV4_CHECKSUM_AT, 0)
        }
        source.copyInto(out, addressesAt, sourceOffset, sourceOffset + addressLength)
        destination.copyInto(out, addressesAt + addressLength, destinationOffset, destinationOffset + addressLength)
        if (!ipv6) putU16(out, outOffset + PacketHeader.IPV4_CHECKSUM_AT, InternetChecksum.of(out, outOffset, ipHeader))

        val udpAt = outOffset + ipHeader
        putU16(out, udpAt, sourcePort)
        putU16(out, udpAt + 2, destinationPort)
        putU16(out, udpAt + 4, udpLength)
        putU16(out, udpAt + PacketHeader.UDP_CHECKSUM_AT, 0)
        payload.copyInto(out, udpAt + PacketHeader.UDP_HEADER, payloadOffset, payloadOffset + payloadLength)
        putU16(out, udpAt + PacketHeader.UDP_CHECKSUM_AT, InternetChecksum.transport(out, addressesAt, addressLength, IpProtocol.UDP, udpAt, udpLength))
        return total
    }

    /** IP 的固定头之后还有多少字节: IPv4 的选项或 IPv6 的扩展头，加上 TCP 或 UDP 的头和负载。 */
    internal fun lengthAfterFixedHeader(packet: Packet): Int {
        val ip = packet.ip
        val transport = packet.transport
        val ipExtra = when (ip) {
            is Ipv4Layer -> ip.options.size
            is Ipv6Layer -> ip.extensions.sumOf { it.body.size + 2 }
        }
        val transportHeader = when (transport) {
            is TcpLayer -> PacketHeader.TCP_MIN_HEADER + transport.options.size
            is UdpLayer -> PacketHeader.UDP_HEADER
        }
        return ipExtra + transportHeader + transport.payload.size
    }

    /** IPv6 头的前 4 个字节: 版本 6、流量类别、流标签。 */
    private fun writeIpv6Start(out: ByteArray, at: Int, trafficClass: Int, flowLabel: Int) {
        out[at] = (0x60 or (trafficClass ushr 4)).toByte()
        out[at + 1] = (((trafficClass and 0x0F) shl 4) or (flowLabel ushr 16)).toByte()
        putU16(out, at + 2, flowLabel and 0xFFFF)
    }

    private const val IPV4_DONT_FRAGMENT = 0x4000
}
