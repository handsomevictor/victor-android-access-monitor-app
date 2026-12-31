package io.github.handsomevictor.accessmonitor.core.net

import io.github.handsomevictor.accessmonitor.core.net.NetSamples.Writer
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.ascii
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.hex
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list

/**
 * 造 TLS ClientHello 样本用的（只在测试里）。格式按 RFC 8446 第 4.1.2 节和 RFC 6066 第 3 节。
 * 里面的随机数、密钥之类全是编的字节，不是任何真实握手的内容。
 */
object TlsSamples {

    const val EXTENSION_SERVER_NAME: Int = 0

    /** 一个扩展: 类型、长度、内容。 */
    fun extension(type: Int, data: ByteArray): ByteArray = Writer().u16(type).u16(data.size).put(data).bytes()

    /** SNI 扩展的内容: 一个列表，每项是（类型，名字）。类型 0 是主机名。 */
    fun serverNames(vararg entries: Pair<Int, ByteArray>): ByteArray {
        val list = Writer()
        for ((type, name) in entries) list.u8(type).u16(name.size).put(name)
        val bytes = list.bytes()
        return Writer().u16(bytes.size).put(bytes).bytes()
    }

    fun sni(host: String): ByteArray = extension(EXTENSION_SERVER_NAME, serverNames(0 to ascii(host)))

    /**
     * 一条 ClientHello 握手消息（带 4 个字节的握手头，不带记录头）。
     * [extensions] 是 null 时没有扩展这一段（很老的客户端）。
     */
    fun clientHello(
        extensions: List<ByteArray>?,
        sessionId: ByteArray = ByteArray(0),
        suites: ByteArray = hex("1301 1302 1303 c02b"),
        compressions: ByteArray = byteArrayOf(0),
    ): ByteArray {
        val body = Writer().u16(0x0303).put(ByteArray(32) { it.toByte() })
            .u8(sessionId.size).put(sessionId)
            .u16(suites.size).put(suites)
            .u8(compressions.size).put(compressions)
        if (extensions != null) {
            val all = extensions.fold(ByteArray(0)) { a, b -> a + b }
            body.u16(all.size).put(all)
        }
        return handshake(1, body.bytes())
    }

    /** 一条握手消息: 类型、3 个字节的长度、内容。 */
    fun handshake(type: Int, body: ByteArray): ByteArray = Writer().u8(type).u24(body.size).put(body).bytes()

    /**
     * 把握手消息装进记录里。[sizes] 是每条记录装多少字节，用完了就循环着用；默认整条消息装一条记录。
     * [minor] 是记录头里版本号的后一个字节。
     */
    fun records(handshake: ByteArray, sizes: List<Int> = listOf(handshake.size), minor: Int = 1): ByteArray {
        val out = Writer()
        var at = 0
        var index = 0
        while (at < handshake.size) {
            val size = minOf(sizes[index % sizes.size].coerceAtLeast(1), handshake.size - at)
            out.u8(22).u8(3).u8(minor).u16(size).put(handshake.copyOfRange(at, at + size))
            at += size
            index++
        }
        return out.bytes()
    }

    /** 一个带 SNI 的 ClientHello，整条在一条记录里。 */
    fun simple(host: String): ByteArray = records(clientHello(listOf(sni(host))))

    /** SNI 以外的扩展: 类型随便（不是 0），内容随便。 */
    private val otherExtension: Arb<ByteArray> = arbitrary {
        extension(Arb.int(1..0xFFFF).bind(), NetSamples.bytes(0..40).bind())
    }

    /** 一个合法的 ClientHello 的各个部分。[host] 是放进去的主机名（大小写可能是乱的）。 */
    class Hello(val host: String, val handshake: ByteArray, val recordSizes: List<Int>) {
        /** 装进记录以后的字节流。 */
        val stream: ByteArray get() = records(handshake, recordSizes)
    }

    /**
     * 任意的合法 ClientHello: 会话标识、密码套件的个数、SNI 前后别的扩展、拆成几条记录都是随机的。
     */
    val hello: Arb<Hello> = arbitrary {
        val lower = NetSamples.hostname.bind()
        val host = if (Arb.boolean().bind()) lower else lower.map { if (Arb.boolean().bind()) it.uppercaseChar() else it }.joinToString("")
        val before = Arb.list(otherExtension, 0..4).bind()
        val after = Arb.list(otherExtension, 0..4).bind()
        val handshake = clientHello(
            extensions = before + listOf(sni(host)) + after,
            sessionId = NetSamples.bytes(0..32).bind(),
            suites = Arb.int(1..20).bind().let { NetSamples.bytes(it * 2..it * 2).bind() },
            compressions = Arb.element(byteArrayOf(0), byteArrayOf(1, 0)).bind(),
        )
        val sizes = if (Arb.boolean().bind()) listOf(handshake.size) else Arb.list(Arb.int(1..handshake.size), 1..6).bind()
        Hello(host, handshake, sizes)
    }
}
