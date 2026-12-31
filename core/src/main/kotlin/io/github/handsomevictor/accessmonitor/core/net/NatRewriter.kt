package io.github.handsomevictor.accessmonitor.core.net

/**
 * 改写包的地址和端口，让 App 的 TCP 连接绕到本机代理上，再把代理的回包改回去
 * （转发方式见 docs/DATA_SOURCES.md 的"抓包"）。
 *
 * 记号: A 是 VPN 网卡的地址，R 是 App 要连的远端地址，sp 是 App 的源端口，dp 是远端端口，P 是本机代理的端口。
 *
 * - [outbound]: App 发出的包 `A:sp → R:dp` 改成 `R:sp → A:P`。
 * - [inbound]: 代理回给 App 的包 `A:P → R:sp` 改成 `R:dp → A:sp`。
 *
 * 两个方向都是"源地址和目的地址对调，再换一个端口"。对调不改变按 16 位相加的和，
 * 所以 IPv4 头的校验和、伪首部那一部分都不用动，只按换掉的那个端口做增量更新。
 *
 * 全部原地改，不新建对象。改完以后 [PacketHeader] 里的端口也跟着更新，其余字段（各个偏移、长度）不变。
 * 只改 [PacketVerdict.OK] 的包；别的包原样不动并返回 false。
 *
 * UDP 的校验和字段是 0（IPv4 上表示没有校验和）时保持 0；更新后算出 0 时写成 0xFFFF。
 * 原来的校验和就是错的话，改写后仍然是错的: 不替坏包"修好"校验和。
 */
object NatRewriter {

    /** 出方向: 对调地址，目的端口换成代理的端口 [proxyPort]。 */
    fun outbound(buf: ByteArray, header: PacketHeader, proxyPort: Int): Boolean {
        if (!rewritable(buf, header) || proxyPort !in PORTS) return false
        swapAddresses(buf, header)
        replacePort(buf, header, header.transportOffset + DESTINATION_PORT_AT, proxyPort)
        header.destinationPort = proxyPort
        return true
    }

    /** 入方向: 对调地址，源端口（代理的端口）换回原来的远端端口 [remotePort]。 */
    fun inbound(buf: ByteArray, header: PacketHeader, remotePort: Int): Boolean {
        if (!rewritable(buf, header) || remotePort !in PORTS) return false
        swapAddresses(buf, header)
        replacePort(buf, header, header.transportOffset, remotePort)
        header.sourcePort = remotePort
        return true
    }

    /**
     * 通用的改写: 源地址、目的地址、源端口、目的端口全部换成给定的值，校验和做增量更新。
     *
     * 新地址从 [source] 的 [sourceOffset] 和 [destination] 的 [destinationOffset] 读，
     * 长度和包里的地址一样（4 或 16）。排不下、端口不在 0 到 65535 之间时不改，返回 false。
     * 新地址就放在 [buf] 里、并且和包里放地址的那一段重叠时也不改，返回 false:
     * 先写的那个地址会盖掉后一个要读的（只是对调的话用 [outbound]、[inbound]）。
     */
    fun rewrite(
        buf: ByteArray,
        header: PacketHeader,
        source: ByteArray,
        sourceOffset: Int,
        destination: ByteArray,
        destinationOffset: Int,
        sourcePort: Int,
        destinationPort: Int,
    ): Boolean {
        if (!rewritable(buf, header) || sourcePort !in PORTS || destinationPort !in PORTS) return false
        val size = header.addressLength
        if (!inRange(source, sourceOffset, size) || !inRange(destination, destinationOffset, size)) return false
        if (overlapsAddresses(buf, header, source, sourceOffset) || overlapsAddresses(buf, header, destination, destinationOffset)) return false

        // 地址的改动: IPv4 头的校验和和 TCP、UDP 的校验和（伪首部）都要算进去。
        var delta = 0L
        var i = 0
        while (i < size) {
            delta += InternetChecksum.delta(u16(buf, header.sourceAddressOffset + i), u16(source, sourceOffset + i))
            delta += InternetChecksum.delta(u16(buf, header.destinationAddressOffset + i), u16(destination, destinationOffset + i))
            i += 2
        }
        source.copyInto(buf, header.sourceAddressOffset, sourceOffset, sourceOffset + size)
        destination.copyInto(buf, header.destinationAddressOffset, destinationOffset, destinationOffset + size)
        if (!header.isIpv6) {
            val field = header.ipOffset + PacketHeader.IPV4_CHECKSUM_AT
            putU16(buf, field, InternetChecksum.apply(u16(buf, field), delta))
        }

        // 端口的改动只影响 TCP、UDP 的校验和。
        delta += InternetChecksum.delta(header.sourcePort, sourcePort)
        delta += InternetChecksum.delta(header.destinationPort, destinationPort)
        putU16(buf, header.transportOffset, sourcePort)
        putU16(buf, header.transportOffset + DESTINATION_PORT_AT, destinationPort)
        header.sourcePort = sourcePort
        header.destinationPort = destinationPort
        updateTransportChecksum(buf, header, delta)
        return true
    }

    private fun rewritable(buf: ByteArray, header: PacketHeader): Boolean =
        header.verdict == PacketVerdict.OK && inRange(buf, header.ipOffset, header.totalLength)

    /** [from] 里 [offset] 起的一个地址，是不是和包里放两个地址的那一段（它们紧挨着）有重叠。 */
    private fun overlapsAddresses(buf: ByteArray, header: PacketHeader, from: ByteArray, offset: Int): Boolean {
        val size = header.addressLength
        return from === buf && offset < header.sourceAddressOffset + size * 2 && offset + size > header.sourceAddressOffset
    }

    private fun swapAddresses(buf: ByteArray, header: PacketHeader) {
        val source = header.sourceAddressOffset
        val destination = header.destinationAddressOffset
        for (i in 0 until header.addressLength) {
            val kept = buf[source + i]
            buf[source + i] = buf[destination + i]
            buf[destination + i] = kept
        }
    }

    /** 把 [at] 处的端口换成 [port]，并更新校验和。 */
    private fun replacePort(buf: ByteArray, header: PacketHeader, at: Int, port: Int) {
        val old = u16(buf, at)
        if (old == port) return
        putU16(buf, at, port)
        updateTransportChecksum(buf, header, InternetChecksum.delta(old, port))
    }

    private fun updateTransportChecksum(buf: ByteArray, header: PacketHeader, delta: Long) {
        val field = header.checksumOffset
        val stored = u16(buf, field)
        // UDP 的 0 是"没有校验和"，不是一个可以更新的值。
        if (header.isUdp && stored == 0) return
        val updated = InternetChecksum.apply(stored, delta)
        putU16(buf, field, if (header.isUdp && updated == 0) 0xFFFF else updated)
    }

    private const val DESTINATION_PORT_AT = 2
    private val PORTS = 0..0xFFFF
}
