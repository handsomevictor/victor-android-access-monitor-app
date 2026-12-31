package io.github.handsomevictor.accessmonitor.core.net

/**
 * 从 TLS 握手的第一条消息（ClientHello）里取 SNI: 客户端明文写出的、它要连的主机名。
 *
 * 流的结构有两层:
 * - 记录层: 每条记录是 5 个字节的头（类型、版本、长度）加内容。握手消息的类型是 22。
 * - 握手层: ClientHello 是 4 个字节的头（类型 1、3 个字节的长度）加内容。
 *   一个 ClientHello 可以拆在几条记录里，所以要先把记录的头去掉、把内容接起来。
 *
 * 做法: 记录头一个字节一个字节地核对（不对马上说"不是 TLS"）；握手内容按 ClientHello 自己写的长度收齐，
 * 收齐以后解析一次。每个字节只看一遍，和分成多少段到达无关。
 *
 * 结论:
 * - [Sniffed.Found]: 取到了主机名，并且它是一个合规矩的域名。
 * - [Sniffed.NoHost]: 是完整合法的 ClientHello，但没有 SNI 扩展、SNI 里没有主机名，或者主机名不合规矩。
 * - [Sniffed.NotMatched]: 不是 TLS，不是 ClientHello，或者格式是坏的。
 * - [Sniffed.TooLong]: ClientHello 自己写的长度超过 [maxHelloBytes]。一看到长度就放弃，不会先收着。
 *
 * 已知的限制: 用了 ECH（加密的 ClientHello）的连接，这里取到的是外层的名字（服务商公用的那个），不是真正要去的站点；
 * 从明文里分不出一个 ClientHello 有没有真的用 ECH。
 */
class TlsSniSniffer(private val maxHelloBytes: Int = DEFAULT_MAX_HELLO_BYTES) : StreamSniffer {

    override var result: Sniffed = Sniffed.NeedMore
        private set

    // 记录层: 正在读记录头的第几个字节；这条记录的内容还剩多少字节没到。
    private var recordHeaderAt = 0
    private var recordLengthHigh = 0
    private var recordRemaining = 0

    // 握手层: 正在读握手头的第几个字节；ClientHello 内容的长度；已经收了多少。
    private var helloHeaderAt = 0
    private var helloLength = 0
    private var helloFilled = 0
    private var hello: ByteArray = EMPTY

    override fun feed(buf: ByteArray, offset: Int, length: Int): Sniffed {
        if (result !== Sniffed.NeedMore || !inRange(buf, offset, length)) return result
        var at = offset
        val end = offset + length
        while (at < end && result === Sniffed.NeedMore) {
            if (recordRemaining == 0) {
                result = recordHeaderByte(u8(buf, at))
                at++
            } else {
                val take = minOf(recordRemaining, end - at)
                result = handshakeBytes(buf, at, take)
                at += take
                recordRemaining -= take
            }
        }
        return result
    }

    /** 记录头的一个字节。 */
    private fun recordHeaderByte(value: Int): Sniffed {
        when (recordHeaderAt) {
            0 -> if (value != RECORD_HANDSHAKE) return Sniffed.NotMatched
            // 版本: 主版本号是 3。次版本号 0 到 4（SSL 3.0 到 TLS 1.3；记录层通常写 1 或 3）。
            1 -> if (value != 3) return Sniffed.NotMatched
            2 -> if (value > 4) return Sniffed.NotMatched
            3 -> recordLengthHigh = value
            else -> {
                val size = (recordLengthHigh shl 8) or value
                // 握手记录不允许是空的；一条记录的内容最多 2^14 字节。
                if (size == 0 || size > MAX_RECORD) return Sniffed.NotMatched
                recordRemaining = size
                recordHeaderAt = 0
                return Sniffed.NeedMore
            }
        }
        recordHeaderAt++
        return Sniffed.NeedMore
    }

    /** 一条握手记录里的 [length] 个字节（去掉了记录头）。 */
    private fun handshakeBytes(buf: ByteArray, offset: Int, length: Int): Sniffed {
        var at = offset
        val end = offset + length
        // 握手头: 类型必须是 ClientHello，后面 3 个字节是长度。
        while (at < end && helloHeaderAt < HANDSHAKE_HEADER) {
            val value = u8(buf, at++)
            if (helloHeaderAt == 0) {
                if (value != HANDSHAKE_CLIENT_HELLO) return Sniffed.NotMatched
            } else {
                helloLength = (helloLength shl 8) or value
            }
            helloHeaderAt++
            if (helloHeaderAt == HANDSHAKE_HEADER) {
                if (helloLength < MIN_HELLO) return Sniffed.NotMatched
                if (helloLength > maxHelloBytes) return Sniffed.TooLong
                hello = ByteArray(helloLength)
            }
        }
        if (helloHeaderAt < HANDSHAKE_HEADER) return Sniffed.NeedMore
        val take = minOf(end - at, helloLength - helloFilled)
        buf.copyInto(hello, helloFilled, at, at + take)
        helloFilled += take
        return if (helloFilled == helloLength) parseHello(hello) else Sniffed.NeedMore
    }

    /**
     * 解析 ClientHello 的内容: 版本（2）、随机数（32）、会话标识（1 字节长度）、密码套件（2 字节长度）、
     * 压缩方法（1 字节长度）、扩展（2 字节长度；很老的客户端没有这一段）。
     */
    private fun parseHello(body: ByteArray): Sniffed {
        val size = body.size
        var at = VERSION_AND_RANDOM
        // 下面每一步先确认要读的长度字段在内容里（MIN_HELLO 保证了会话标识的长度读得到）。
        val sessionId = u8(body, at)
        if (sessionId > MAX_SESSION_ID) return Sniffed.NotMatched
        at += 1 + sessionId
        if (size - at < 2) return Sniffed.NotMatched
        val suites = u16(body, at)
        if (suites < 2 || suites % 2 != 0) return Sniffed.NotMatched
        at += 2
        if (size - at < suites + 1) return Sniffed.NotMatched
        at += suites
        val compressions = u8(body, at)
        at += 1
        if (compressions < 1 || size - at < compressions) return Sniffed.NotMatched
        at += compressions
        if (at == size) return Sniffed.NoHost
        if (size - at < 2) return Sniffed.NotMatched
        val extensionsLength = u16(body, at)
        at += 2
        if (size - at < extensionsLength) return Sniffed.NotMatched
        val extensionsEnd = at + extensionsLength

        // 一个扩展是类型（2）、长度（2）、内容。SNI 不一定排在第一个，所以要一个个跳过去找。
        while (at < extensionsEnd) {
            if (extensionsEnd - at < 4) return Sniffed.NotMatched
            val type = u16(body, at)
            val extensionLength = u16(body, at + 2)
            at += 4
            if (extensionsEnd - at < extensionLength) return Sniffed.NotMatched
            if (type == EXTENSION_SERVER_NAME) return serverName(body, at, extensionLength)
            at += extensionLength
        }
        return Sniffed.NoHost
    }

    /**
     * SNI 扩展的内容: 一个列表（2 字节长度），每项是类型（1）、长度（2）、名字。
     * 取类型是 host_name（0）的第一项。
     */
    private fun serverName(body: ByteArray, offset: Int, length: Int): Sniffed {
        if (length < 2) return Sniffed.NotMatched
        val listLength = u16(body, offset)
        if (listLength > length - 2) return Sniffed.NotMatched
        var at = offset + 2
        val end = at + listLength
        while (at < end) {
            if (end - at < 3) return Sniffed.NotMatched
            val type = u8(body, at)
            val nameLength = u16(body, at + 1)
            at += 3
            if (end - at < nameLength) return Sniffed.NotMatched
            if (type == NAME_TYPE_HOST) {
                val host = Hostnames.normalize(body, at, nameLength) ?: return Sniffed.NoHost
                return Sniffed.Found(host, HostSource.SNI)
            }
            at += nameLength
        }
        return Sniffed.NoHost
    }

    companion object {
        /**
         * ClientHello 的内容最多收这么多字节（一条 TLS 记录的上限）。
         * 现在常见的在 2 KB 以内（带抗量子密钥交换的那种稍长）；超过这个数的不看。
         */
        const val DEFAULT_MAX_HELLO_BYTES: Int = 16 * 1024

        private const val RECORD_HANDSHAKE = 22
        private const val MAX_RECORD = 16 * 1024
        private const val HANDSHAKE_CLIENT_HELLO = 1
        private const val HANDSHAKE_HEADER = 4
        private const val VERSION_AND_RANDOM = 2 + 32
        private const val MAX_SESSION_ID = 32

        /** 最短的 ClientHello: 版本、随机数、空的会话标识、一个密码套件、一个压缩方法。 */
        private const val MIN_HELLO = VERSION_AND_RANDOM + 1 + 2 + 2 + 1 + 1
        private const val EXTENSION_SERVER_NAME = 0
        private const val NAME_TYPE_HOST = 0
        private val EMPTY = ByteArray(0)
    }
}
