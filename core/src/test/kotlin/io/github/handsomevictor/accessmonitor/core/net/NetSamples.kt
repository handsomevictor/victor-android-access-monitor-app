package io.github.handsomevictor.accessmonitor.core.net

import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.byte
import io.kotest.property.arbitrary.byteArray
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import java.io.ByteArrayOutputStream
import java.net.InetAddress

/**
 * `net` 包的测试共用的东西: 写样本的小工具、对照用的校验和、生成器。
 *
 * 样本全部是手工排的或者生成的，没有任何真实抓到的包。
 * 写死的域名只用 `example.com` 这一类保留域名，写死的地址只用文档保留网段和 10.x。
 */
object NetSamples {

    /** 十六进制的文字读成字节。空白随便加，方便按字段分开写。 */
    fun hex(text: String): ByteArray {
        val digits = text.filterNot { it.isWhitespace() }
        require(digits.length % 2 == 0) { "十六进制的位数必须是偶数" }
        return ByteArray(digits.length / 2) { digits.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    /** 文字写法的地址。只接受地址，不查域名。 */
    fun ip(text: String): IpAddress {
        require(text.all { it.isDigit() || it in "abcdefABCDEF.:" }) { "只能写 IP 地址" }
        return IpAddress.of(InetAddress.getByName(text).address)!!
    }

    fun octets(text: String): Octets = Octets.of(hex(text))

    fun ascii(text: String): ByteArray = text.toByteArray(Charsets.US_ASCII)

    /** 按顺序写字节的小工具。 */
    class Writer {
        private val out = ByteArrayOutputStream()

        fun u8(value: Int): Writer = apply { out.write(value) }

        fun u16(value: Int): Writer = apply {
            out.write(value ushr 8)
            out.write(value)
        }

        fun u24(value: Int): Writer = apply {
            out.write(value ushr 16)
            u16(value)
        }

        fun u32(value: Long): Writer = apply {
            u16((value ushr 16).toInt())
            u16(value.toInt())
        }

        fun put(bytes: ByteArray): Writer = apply { out.write(bytes) }

        fun bytes(): ByteArray = out.toByteArray()
    }

    // ---------------------------------------------------------------- 对照用的校验和

    /**
     * 校验和的另一种写法，给测试当对照: 一个字节一个字节地加（偶数位的字节算高 8 位），最后折叠、取反。
     * 和被测的实现没有共用的代码。
     */
    fun referenceChecksum(bytes: ByteArray): Int {
        var sum = 0L
        for (i in bytes.indices) {
            val value = (bytes[i].toInt() and 0xFF).toLong()
            sum += if (i % 2 == 0) value shl 8 else value
        }
        while (sum > 0xFFFF) sum = (sum and 0xFFFF) + (sum shr 16)
        return sum.toInt().inv() and 0xFFFF
    }

    /** 从头算 [packet] 的 IPv4 头校验和: 把头拷出来、校验和字段清零再算。 */
    fun referenceIpv4Checksum(packet: ByteArray): Int {
        val header = packet.copyOfRange(0, (packet[0].toInt() and 0x0F) * 4)
        header[10] = 0
        header[11] = 0
        return referenceChecksum(header)
    }

    /**
     * 从头算 [packet] 的 TCP 或 UDP 校验和: 拼出伪首部加整段（校验和字段清零）再算。
     * UDP 算出 0 时是 0xFFFF。各段的位置取自 [PacketHeader]，求和不用被测的代码。
     */
    fun referenceTransportChecksum(packet: ByteArray): Int {
        val header = PacketHeader()
        check(header.parse(packet, 0, packet.size) == PacketVerdict.OK)
        val segment = packet.copyOfRange(header.transportOffset, header.transportOffset + header.transportLength)
        val field = header.checksumOffset - header.transportOffset
        segment[field] = 0
        segment[field + 1] = 0
        val pseudo = Writer()
            .put(packet.copyOfRange(header.sourceAddressOffset, header.sourceAddressOffset + header.addressLength))
            .put(packet.copyOfRange(header.destinationAddressOffset, header.destinationAddressOffset + header.addressLength))
        if (header.isIpv6) {
            pseudo.u32(segment.size.toLong()).u8(0).u8(0).u8(0).u8(header.protocol)
        } else {
            pseudo.u8(0).u8(header.protocol).u16(segment.size)
        }
        val checksum = referenceChecksum(pseudo.put(segment).bytes())
        return if (header.isUdp && checksum == 0) 0xFFFF else checksum
    }

    /** 包里写着的 TCP 或 UDP 校验和。 */
    fun storedTransportChecksum(packet: ByteArray): Int {
        val header = PacketHeader()
        check(header.parse(packet, 0, packet.size) == PacketVerdict.OK)
        return u16(packet, header.checksumOffset)
    }

    /** 包里写着的 IPv4 头校验和。 */
    fun storedIpv4Checksum(packet: ByteArray): Int = u16(packet, 10)

    // ---------------------------------------------------------------- 生成器

    /** 端口: 随机的，加上边界和常见的几个。 */
    val port: Arb<Int> = Arb.choice(Arb.int(0..0xFFFF), Arb.element(0, 1, 53, 80, 443, 0xFFFE, 0xFFFF))

    private fun address(size: Int): Arb<IpAddress> = Arb.choice(
        Arb.byteArray(Arb.constant(size), Arb.byte()),
        // 全 0 和全 1: 按 16 位相加时的两个边界。
        Arb.element(ByteArray(size), ByteArray(size) { 0xFF.toByte() }),
    ).map { IpAddress.of(it)!! }

    val ipv4Address: Arb<IpAddress> = address(IpAddress.IPV4_LENGTH)
    val ipv6Address: Arb<IpAddress> = address(IpAddress.IPV6_LENGTH)

    fun bytes(sizes: IntRange): Arb<ByteArray> = Arb.byteArray(Arb.int(sizes), Arb.byte())

    /** 负载: 多数很短，有空的、奇数长的，偶尔全是 0xFF。 */
    val payload: Arb<Octets> = Arb.choice(
        bytes(0..64),
        bytes(0..600),
        Arb.int(0..33).map { size -> ByteArray(size) { 0xFF.toByte() } },
        Arb.constant(ByteArray(0)),
    ).map { Octets.of(it) }

    /** 合法的 IPv4 选项: 空的、全是 NOP、路由器警告、带结束标记的。没有源路由。 */
    private val ipv4Options: Arb<Octets> = Arb.element("", "01010101", "94040000", "9404000001010101", "07070400000000" + "00", "01010100").map { octets(it) }

    val ipv4Layer: Arb<Ipv4Layer> = arbitrary {
        Ipv4Layer(
            source = ipv4Address.bind(),
            destination = ipv4Address.bind(),
            typeOfService = Arb.int(0..0xFF).bind(),
            identification = Arb.int(0..0xFFFF).bind(),
            dontFragment = Arb.boolean().bind(),
            timeToLive = Arb.int(0..0xFF).bind(),
            options = ipv4Options.bind(),
        )
    }

    /** 合法的 IPv6 扩展头: 逐跳选项和目的选项里是填充，路由头的剩余段数是 0。 */
    private val ipv6Extension: Arb<Ipv6Extension> = Arb.element(
        Ipv6Extension(IpProtocol.HOP_BY_HOP, octets("010400000000")),
        Ipv6Extension(IpProtocol.DESTINATION_OPTIONS, octets("010400000000")),
        Ipv6Extension(IpProtocol.DESTINATION_OPTIONS, octets("010c" + "00".repeat(12))),
        Ipv6Extension(IpProtocol.ROUTING, octets("000000000000")),
    )

    val ipv6Layer: Arb<Ipv6Layer> = arbitrary {
        Ipv6Layer(
            source = ipv6Address.bind(),
            destination = ipv6Address.bind(),
            trafficClass = Arb.int(0..0xFF).bind(),
            flowLabel = Arb.int(0..0xFFFFF).bind(),
            hopLimit = Arb.int(0..0xFF).bind(),
            extensions = Arb.list(ipv6Extension, 0..3).bind(),
        )
    }

    private val sequence: Arb<Long> = Arb.choice(Arb.long(0L..0xFFFF_FFFFL), Arb.element(0L, 1L, 0xFFFF_FFFFL))

    val tcpLayer: Arb<TcpLayer> = arbitrary {
        TcpLayer(
            sourcePort = port.bind(),
            destinationPort = port.bind(),
            sequence = sequence.bind(),
            acknowledgment = sequence.bind(),
            flags = Arb.choice(Arb.int(0..0xFF), Arb.element(TcpFlags.SYN, TcpFlags.SYN or TcpFlags.ACK, TcpFlags.ACK, TcpFlags.FIN or TcpFlags.ACK, TcpFlags.RST)).bind(),
            window = Arb.int(0..0xFFFF).bind(),
            urgentPointer = Arb.int(0..0xFFFF).bind(),
            options = Arb.int(0..10).bind().let { words -> Octets.of(bytes(words * 4..words * 4).bind()) },
            payload = payload.bind(),
        )
    }

    fun udpLayer(mayOmitChecksum: Boolean): Arb<UdpLayer> = arbitrary {
        UdpLayer(
            sourcePort = port.bind(),
            destinationPort = port.bind(),
            payload = payload.bind(),
            checksummed = !mayOmitChecksum || Arb.int(0..3).bind() != 0,
        )
    }

    /** 任意的包: IPv4 或 IPv6，TCP 或 UDP。 */
    val packet: Arb<Packet> = arbitrary {
        val ipv6 = Arb.boolean().bind()
        val ip: IpLayer = if (ipv6) ipv6Layer.bind() else ipv4Layer.bind()
        val transport: TransportLayer = if (Arb.boolean().bind()) tcpLayer.bind() else udpLayer(mayOmitChecksum = !ipv6).bind()
        Packet(ip, transport)
    }

    private const val LABEL_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789-_"

    private val label: Arb<String> = Arb.list(Arb.element(LABEL_CHARS.toList()), 1..12).map { it.joinToString("") }

    /** 合规矩的域名（小写）: 前面 0 到 3 段是随机的，结尾是保留给文档和测试用的名字。 */
    val hostname: Arb<String> = arbitrary {
        val labels = Arb.list(label, 0..3).bind() + Arb.element("example.com", "example.org", "example.net", "example", "test", "invalid").bind()
        labels.joinToString(".")
    }

    /** 把一串字节按随机的位置切成几段（可能有空段）。段接起来还是原来那串。 */
    fun split(bytes: ByteArray, cuts: List<Int>): List<ByteArray> {
        val points = (cuts.map { if (bytes.isEmpty()) 0 else it % (bytes.size + 1) } + listOf(0, bytes.size)).sorted()
        return points.zipWithNext { from, to -> bytes.copyOfRange(from, to) }
    }

    val cuts: Arb<List<Int>> = Arb.list(Arb.int(0..Int.MAX_VALUE), 0..12)

    /** 怎么把一串字节改坏: [how] 是哪一种改法，[position] 是在哪，[value] 是改成什么。 */
    data class Damage(val how: Int, val position: Int, val value: Int)

    val damage: Arb<Damage> = arbitrary {
        Damage(Arb.int(0..2).bind(), Arb.int(0..Int.MAX_VALUE).bind(), Arb.int(0..255).bind())
    }

    /** 把 [bytes] 改坏一点: 改一个字节、截短、或者在中间插一段。 */
    fun damaged(bytes: ByteArray, damage: Damage): ByteArray {
        if (bytes.isEmpty()) return bytes
        val at = damage.position % bytes.size
        val value = damage.value
        return when (damage.how) {
            0 -> bytes.copyOf().also { it[at] = value.toByte() }
            1 -> bytes.copyOf(at)
            else -> bytes.copyOfRange(0, at) + ByteArray(value % 7) { value.toByte() } + bytes.copyOfRange(at, bytes.size)
        }
    }

    /** 两个端口。 */
    val ports: Arb<Pair<Int, Int>> = arbitrary { port.bind() to port.bind() }
}
