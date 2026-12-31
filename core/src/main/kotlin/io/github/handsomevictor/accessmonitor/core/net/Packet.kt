package io.github.handsomevictor.accessmonitor.core.net

// 一个包的不可变表示: 按字段写，方便测试里构造样本、核对解析结果，也用来构造少量要自己发的包。
// 逐包处理的路径不用这些类（每个包都建一堆对象太浪费），用 PacketHeader 直接在数组上读和改。
//
// 字段不合法（端口超出范围、选项长度不是 4 的倍数等）时构造函数抛 IllegalArgumentException:
// 这些值是写代码的人给的，不是从网络上来的。

/** IP 层。 */
sealed interface IpLayer {
    val source: IpAddress
    val destination: IpAddress
}

/**
 * IPv4 头。总长度、协议号、头校验和在构造字节时算出来，不在这里。
 * 没有表示分片的字段: 分片的包不处理，也不会构造。
 */
data class Ipv4Layer(
    override val source: IpAddress,
    override val destination: IpAddress,

    /** 第 2 个字节（DSCP 和 ECN）。 */
    val typeOfService: Int = 0,
    val identification: Int = 0,
    val dontFragment: Boolean = true,
    val timeToLive: Int = DEFAULT_HOP_LIMIT,

    /** 选项，原样的字节。长度是 4 的倍数，最多 40。 */
    val options: Octets = Octets.EMPTY,
) : IpLayer {
    init {
        require(!source.isIpv6 && !destination.isIpv6) { "IPv4 头里只能放 IPv4 地址" }
        require(typeOfService in BYTE && timeToLive in BYTE && identification in WORD) { "字段超出范围" }
        require(options.size % 4 == 0 && options.size <= MAX_OPTIONS) { "选项长度必须是 4 的倍数，最多 40" }
    }
}

/**
 * IPv6 的一个扩展头（逐跳选项、路由、目的选项）。
 * [body] 是头两个字节（下一个头的类型、长度）之后的内容；加上那两个字节必须是 8 的倍数。
 */
data class Ipv6Extension(val type: Int, val body: Octets) {
    init {
        require(type == IpProtocol.HOP_BY_HOP || type == IpProtocol.ROUTING || type == IpProtocol.DESTINATION_OPTIONS) {
            "只支持逐跳选项、路由、目的选项三种扩展头"
        }
        require((body.size + 2) % PacketHeader.IPV6_EXTENSION_UNIT == 0 && body.size + 2 <= MAX_EXTENSION) {
            "扩展头的长度必须是 8 的倍数，最多 2048"
        }
    }

    private companion object {
        const val MAX_EXTENSION = 256 * PacketHeader.IPV6_EXTENSION_UNIT
    }
}

/** IPv6 头。负载长度和"下一个头"在构造字节时算出来。 */
data class Ipv6Layer(
    override val source: IpAddress,
    override val destination: IpAddress,
    val trafficClass: Int = 0,
    val flowLabel: Int = 0,
    val hopLimit: Int = DEFAULT_HOP_LIMIT,
    val extensions: List<Ipv6Extension> = emptyList(),
) : IpLayer {
    init {
        require(source.isIpv6 && destination.isIpv6) { "IPv6 头里只能放 IPv6 地址" }
        require(trafficClass in BYTE && hopLimit in BYTE && flowLabel in 0..0xFFFFF) { "字段超出范围" }
    }
}

/** TCP 或 UDP。 */
sealed interface TransportLayer {
    val sourcePort: Int
    val destinationPort: Int
    val payload: Octets
}

/** TCP 头和负载。数据偏移和校验和在构造字节时算出来。 */
data class TcpLayer(
    override val sourcePort: Int,
    override val destinationPort: Int,

    /** 序号，0 到 2^32-1。 */
    val sequence: Long = 0,
    val acknowledgment: Long = 0,

    /** 标志位那个字节，见 [TcpFlags]。 */
    val flags: Int = TcpFlags.ACK,
    val window: Int = 0xFFFF,
    val urgentPointer: Int = 0,

    /** 选项，原样的字节。长度是 4 的倍数，最多 40。 */
    val options: Octets = Octets.EMPTY,
    override val payload: Octets = Octets.EMPTY,
) : TransportLayer {
    init {
        require(sourcePort in WORD && destinationPort in WORD && window in WORD && urgentPointer in WORD && flags in BYTE) { "字段超出范围" }
        require(sequence in SEQUENCE && acknowledgment in SEQUENCE) { "序号超出范围" }
        require(options.size % 4 == 0 && options.size <= MAX_OPTIONS) { "选项长度必须是 4 的倍数，最多 40" }
    }
}

/**
 * UDP 头和负载。长度和校验和在构造字节时算出来。
 *
 * [checksummed] 为 false 表示校验和字段写 0（"没有校验和"）。只有 IPv4 允许。
 */
data class UdpLayer(
    override val sourcePort: Int,
    override val destinationPort: Int,
    override val payload: Octets = Octets.EMPTY,
    val checksummed: Boolean = true,
) : TransportLayer {
    init {
        require(sourcePort in WORD && destinationPort in WORD) { "端口超出范围" }
    }
}

/** 一个完整的包。 */
data class Packet(val ip: IpLayer, val transport: TransportLayer) {
    init {
        require(ip is Ipv4Layer || transport !is UdpLayer || transport.checksummed) { "IPv6 上的 UDP 必须有校验和" }
        require(PacketCodec.lengthAfterFixedHeader(this) + (if (ip is Ipv4Layer) PacketHeader.IPV4_MIN_HEADER else 0) <= 0xFFFF) {
            "包太长，长度字段放不下"
        }
    }

    /** 这个包的字节。 */
    fun toBytes(): ByteArray = PacketCodec.encode(this)
}

internal const val DEFAULT_HOP_LIMIT = 64
internal const val MAX_OPTIONS = 40
private val BYTE = 0..0xFF
private val WORD = 0..0xFFFF
private val SEQUENCE = 0L..0xFFFF_FFFFL
