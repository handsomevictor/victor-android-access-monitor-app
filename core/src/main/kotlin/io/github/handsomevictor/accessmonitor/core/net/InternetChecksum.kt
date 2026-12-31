package io.github.handsomevictor.accessmonitor.core.net

/**
 * 互联网校验和（RFC 1071）: IPv4 头、TCP、UDP 用的都是它。
 *
 * 做法: 把数据按 16 位大端一个个加起来，进位绕回最低位（反码加法），最后按位取反。
 * 核对时把校验和字段也一起加进去，结果应该是 0xFFFF。
 *
 * 改了地址和端口以后不重算整包，用增量更新（RFC 1624）: 只和改动的那几个 16 位有关。
 *
 * 这里的函数都不检查包是否合法: [PacketHeader] 必须是对同一个数组解析得到 [PacketVerdict.OK] 的结果
 * （IPv4 头的两个函数在 [PacketVerdict.FRAGMENT]、[PacketVerdict.UNSUPPORTED] 时也可以用）。
 */
object InternetChecksum {

    /**
     * 把 [length] 个字节按 16 位大端加起来，不折叠、不取反。
     * 字节数是奇数时，最后一个字节当高 8 位，低 8 位补 0。范围不在数组里时返回 0。
     *
     * 用 Long 累加: 一个 65535 字节的包加上伪首部，和已经装不进 Int。
     */
    fun sum(buf: ByteArray, offset: Int, length: Int): Long {
        if (!inRange(buf, offset, length)) return 0
        var total = 0L
        var at = offset
        val pairsEnd = offset + (length and 1.inv())
        while (at < pairsEnd) {
            total += u16(buf, at)
            at += 2
        }
        if (length and 1 == 1) total += u8(buf, at) shl 8
        return total
    }

    /** 把累加的和折成 16 位: 高位的进位加回低位，直到没有进位。[sum] 不能是负数。 */
    fun fold(sum: Long): Int {
        var folded = sum
        while (folded ushr 16 != 0L) folded = (folded and 0xFFFF) + (folded ushr 16)
        return folded.toInt()
    }

    /** 一段数据的校验和（RFC 1071）。 */
    fun of(buf: ByteArray, offset: Int, length: Int): Int = fold(sum(buf, offset, length)).inv() and 0xFFFF

    // ---------------------------------------------------------------- IPv4 头

    /** 按现在的内容算出 IPv4 头应有的校验和（算的时候把校验和字段当成 0）。 */
    fun ipv4Header(buf: ByteArray, header: PacketHeader): Int {
        val start = header.ipOffset
        val field = start + PacketHeader.IPV4_CHECKSUM_AT
        val total = sum(buf, start, PacketHeader.IPV4_CHECKSUM_AT) + sum(buf, field + 2, header.transportOffset - (field + 2))
        return fold(total).inv() and 0xFFFF
    }

    /** IPv4 头的校验和对不对。 */
    fun ipv4HeaderValid(buf: ByteArray, header: PacketHeader): Boolean =
        fold(sum(buf, header.ipOffset, header.transportOffset - header.ipOffset)) == 0xFFFF

    // ---------------------------------------------------------------- TCP 和 UDP

    /**
     * 按现在的内容算出 TCP 或 UDP 应有的校验和（算的时候把校验和字段当成 0）。
     *
     * 算进去的有: 伪首部（源地址、目的地址、协议号、长度；IPv4 和 IPv6 的伪首部加起来是同一个式子）、
     * TCP 或 UDP 的头、负载。
     *
     * UDP 算出来是 0 时返回 0xFFFF: UDP 头里的 0 表示"没有校验和"，所以真的算出 0 要换一种写法
     * （反码里 0x0000 和 0xFFFF 是同一个数）。
     */
    fun transport(buf: ByteArray, header: PacketHeader): Int = transport(
        buf = buf,
        addressesOffset = header.sourceAddressOffset,
        addressLength = header.addressLength,
        protocol = header.protocol,
        transportOffset = header.transportOffset,
        transportLength = header.transportLength,
    )

    /**
     * 同上，不需要 [PacketHeader]: 构造包的时候用。
     * 源地址和目的地址必须紧挨着放在 [addressesOffset]（IPv4 和 IPv6 的头里都是这样）。
     */
    internal fun transport(
        buf: ByteArray,
        addressesOffset: Int,
        addressLength: Int,
        protocol: Int,
        transportOffset: Int,
        transportLength: Int,
    ): Int {
        val field = transportOffset + if (protocol == IpProtocol.TCP) PacketHeader.TCP_CHECKSUM_AT else PacketHeader.UDP_CHECKSUM_AT
        // 校验和字段在头里的位置是偶数，从它两边分开加不会错开 16 位的对齐。
        val total = sum(buf, addressesOffset, addressLength * 2) + protocol + transportLength +
            sum(buf, transportOffset, field - transportOffset) +
            sum(buf, field + 2, transportOffset + transportLength - (field + 2))
        val checksum = fold(total).inv() and 0xFFFF
        return if (protocol == IpProtocol.UDP && checksum == 0) 0xFFFF else checksum
    }

    /**
     * TCP 或 UDP 的校验和对不对。
     *
     * UDP 的校验和字段是 0 时: IPv4 上表示发送方没有算，算对；IPv6 上不允许没有校验和，算不对。
     */
    fun transportValid(buf: ByteArray, header: PacketHeader): Boolean {
        if (header.isUdp && u16(buf, header.checksumOffset) == 0) return !header.isIpv6
        val total = sum(buf, header.sourceAddressOffset, header.addressLength * 2) + header.protocol + header.transportLength +
            sum(buf, header.transportOffset, header.transportLength)
        return fold(total) == 0xFFFF
    }

    /** 重算并写回 IPv4 头的校验和。IPv6 没有头校验和，什么都不做。 */
    fun writeIpv4Header(buf: ByteArray, header: PacketHeader) {
        if (header.version != 4) return
        putU16(buf, header.ipOffset + PacketHeader.IPV4_CHECKSUM_AT, ipv4Header(buf, header))
    }

    /** 重算并写回 TCP 或 UDP 的校验和。 */
    fun writeTransport(buf: ByteArray, header: PacketHeader) {
        putU16(buf, header.checksumOffset, transport(buf, header))
    }

    // ---------------------------------------------------------------- 增量更新

    /**
     * 数据里一个 16 位从 [oldWord] 改成 [newWord] 之后的校验和（RFC 1624 的式 3）:
     * `HC' = ~(~HC + ~m + m')`。
     *
     * 用式 3 而不是更早的 RFC 1141 的写法: 那个写法在结果该是 0 的时候会给出 0xFFFF 的另一种表示。
     */
    fun update(checksum: Int, oldWord: Int, newWord: Int): Int = apply(checksum, delta(oldWord, newWord))

    /**
     * 一个 16 位的改动要加到校验和里的量（`~m + m'`）。几处改动的量可以先加在一起，再 [apply] 一次。
     */
    fun delta(oldWord: Int, newWord: Int): Long = ((oldWord.inv() and 0xFFFF) + (newWord and 0xFFFF)).toLong()

    /** 把累计的改动量 [delta] 用到 [checksum] 上。 */
    fun apply(checksum: Int, delta: Long): Int = fold((checksum.inv() and 0xFFFF) + delta).inv() and 0xFFFF
}
