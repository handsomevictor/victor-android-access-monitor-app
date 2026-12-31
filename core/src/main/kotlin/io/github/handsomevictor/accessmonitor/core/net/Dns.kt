package io.github.handsomevictor.accessmonitor.core.net

/** 用到的 DNS 记录类型。 */
object DnsType {
    const val A: Int = 1
    const val CNAME: Int = 5
    const val AAAA: Int = 28
}

/** 问题: 查哪个名字的哪种记录。 */
data class DnsQuestion(val name: String, val type: Int)

/** 应答里的一条记录。只留用得上的两种，别的类型解析时跳过。 */
sealed interface DnsRecord {
    /** 这条记录是哪个名字的。 */
    val name: String

    /** 可以缓存多少秒。 */
    val ttlSeconds: Long
}

/** A 或 AAAA: [name] 的地址是 [address]。 */
data class DnsAddressRecord(override val name: String, override val ttlSeconds: Long, val address: IpAddress) : DnsRecord

/** CNAME: [name] 是 [target] 的别名。 */
data class DnsAliasRecord(override val name: String, override val ttlSeconds: Long, val target: String) : DnsRecord

/** 一个地址对应到最初查询的那个名字。 */
data class DnsResolution(val queryName: String, val address: IpAddress, val ttlSeconds: Long)

/**
 * 一个 DNS 报文里用得上的部分: 问题和应答两节。权威和附加两节不读。
 *
 * 名字都是小写、不带末尾的点；根是 `.`。标签里不是可见 ASCII 的字节、点和反斜杠写成 `\DDD`（三位十进制），
 * 所以读出来的名字里不会有控制字符，也不会把标签里的点误当成分隔。
 */
data class DnsMessage(
    val id: Int,
    val isResponse: Boolean,

    /** 应答码。0 是成功，3 是名字不存在。 */
    val responseCode: Int,

    /** 应答被截短了（UDP 放不下）。里面的记录可能不全。 */
    val truncated: Boolean,
    val questions: List<DnsQuestion>,
    val answers: List<DnsRecord>,
) {

    /**
     * 这个应答说明了哪些地址属于查询的名字。
     *
     * 从问题里的名字出发，顺着 CNAME 一路走下去（`a → b → c`），走到的名字上的 A 和 AAAA 记录
     * 都记在最初查询的那个名字 `a` 上: App 问的是 `a`，之后连过去的地址应该显示成 `a`。
     * 和查询的名字接不上的记录不算（不把 App 没问过的名字安到一个地址上）。
     *
     * CNAME 成环或者太长时，只走到 [DnsParser.MAX_ALIAS_CHAIN] 步为止。不是应答的报文返回空。
     */
    fun resolutions(): List<DnsResolution> {
        if (!isResponse) return emptyList()
        val aliases = HashMap<String, String>()
        for (record in answers) {
            // 同一个名字有两条 CNAME 是不合规矩的应答；只认第一条。
            if (record is DnsAliasRecord) aliases.putIfAbsent(record.name, record.target)
        }
        val out = LinkedHashSet<DnsResolution>()
        for (question in questions) {
            val chain = HashSet<String>()
            var name: String? = question.name
            var steps = 0
            while (name != null && steps <= DnsParser.MAX_ALIAS_CHAIN && chain.add(name)) {
                name = aliases[name]
                steps++
            }
            for (record in answers) {
                if (record is DnsAddressRecord && record.name in chain) {
                    out += DnsResolution(question.name, record.address, record.ttlSeconds)
                }
            }
        }
        return out.toList()
    }
}

/**
 * DNS 报文的解析（RFC 1035）。只解析，不构造。
 *
 * 报文来自网络，一个字节都不能信: 任何输入都只返回 [DnsMessage] 或 null（读不懂），不抛异常，也不会停不下来。
 * 报文里只要有一处读不懂（名字坏了、记录伸到报文外、个数对不上），整个报文都不认:
 * 宁可少显示一个域名，也不从一个坏报文里拼出一个。
 */
object DnsParser {

    /** DNS 头的长度。 */
    const val HEADER_LENGTH: Int = 12

    /** 问题最多这么多个。正常是 1 个。 */
    const val MAX_QUESTIONS: Int = 8

    /** 应答最多这么多条。更多的整个报文不认。 */
    const val MAX_ANSWERS: Int = 256

    /** 一个名字里最多跟这么多次压缩指针。 */
    const val MAX_POINTER_HOPS: Int = 16

    /** 顺着 CNAME 最多走这么多步。 */
    const val MAX_ALIAS_CHAIN: Int = 16

    /** 名字在报文里最长 255 个字节（含最后表示根的那个 0）。 */
    private const val MAX_NAME_WIRE = 255

    /** 最多 127 个标签（每个至少 2 个字节），加上指针的次数，再加结尾。读一个名字的循环不会超过这么多轮。 */
    private const val MAX_NAME_STEPS = 127 + MAX_POINTER_HOPS + 1

    private const val CLASS_IN = 1
    private const val FLAG_RESPONSE = 0x8000
    private const val FLAG_TRUNCATED = 0x0200
    private const val OPCODE_MASK = 0x7800
    private const val RCODE_MASK = 0x000F
    private const val POINTER_TAG = 0xC0

    /** 解析 [buf] 里 [offset] 起、长 [length] 的一个 DNS 报文（UDP 的负载，或者 TCP 上去掉两个字节长度之后的部分）。 */
    fun parse(buf: ByteArray, offset: Int = 0, length: Int = buf.size - offset): DnsMessage? {
        if (!inRange(buf, offset, length) || length < HEADER_LENGTH) return null
        val flags = u16(buf, offset + 2)
        // 只认标准查询（操作码 0）。别的操作（比如动态更新）各节的含义不一样。
        if (flags and OPCODE_MASK != 0) return null
        val questionCount = u16(buf, offset + 4)
        val answerCount = u16(buf, offset + 6)
        if (questionCount > MAX_QUESTIONS || answerCount > MAX_ANSWERS) return null

        val reader = Reader(buf, offset, offset + length)
        reader.at = offset + HEADER_LENGTH

        val questions = ArrayList<DnsQuestion>(questionCount)
        for (i in 0 until questionCount) {
            val name = reader.name() ?: return null
            if (reader.remaining < 4) return null
            questions += DnsQuestion(name, u16(buf, reader.at))
            reader.at += 4
        }

        val answers = ArrayList<DnsRecord>()
        for (i in 0 until answerCount) {
            val name = reader.name() ?: return null
            if (reader.remaining < 10) return null
            val type = u16(buf, reader.at)
            val recordClass = u16(buf, reader.at + 2)
            val ttl = u32(buf, reader.at + 4)
            val dataLength = u16(buf, reader.at + 8)
            reader.at += 10
            if (reader.remaining < dataLength) return null
            val dataEnd = reader.at + dataLength
            if (recordClass == CLASS_IN) {
                when (type) {
                    DnsType.A, DnsType.AAAA -> {
                        val expected = if (type == DnsType.A) IpAddress.IPV4_LENGTH else IpAddress.IPV6_LENGTH
                        if (dataLength != expected) return null
                        val address = IpAddress.of(buf, reader.at, dataLength) ?: return null
                        answers += DnsAddressRecord(name, ttl, address)
                    }
                    DnsType.CNAME -> {
                        val target = reader.name() ?: return null
                        // 别名必须正好占满这条记录的数据。
                        if (reader.at != dataEnd) return null
                        answers += DnsAliasRecord(name, ttl, target)
                    }
                }
            }
            reader.at = dataEnd
        }

        return DnsMessage(
            id = u16(buf, offset),
            isResponse = flags and FLAG_RESPONSE != 0,
            responseCode = flags and RCODE_MASK,
            truncated = flags and FLAG_TRUNCATED != 0,
            questions = questions,
            answers = answers,
        )
    }

    /**
     * TCP 上的 DNS: 每个报文前面有两个字节的长度。
     *
     * [buf] 里 [offset] 起的 [length] 个字节是已经收到的流。第一个报文收全了就返回它的长度
     * （报文本身从 `offset + 2` 开始；下一个报文从 `offset + 2 + 返回值` 开始）；
     * 还没收全返回 [NEED_MORE]。长度可能是 0（空报文，交给 [parse] 会读不懂）。
     */
    fun tcpMessageLength(buf: ByteArray, offset: Int, length: Int): Int {
        if (!inRange(buf, offset, length) || length < 2) return NEED_MORE
        val size = u16(buf, offset)
        return if (length - 2 >= size) size else NEED_MORE
    }

    /** [tcpMessageLength]: 还没收全。 */
    const val NEED_MORE: Int = -1

    /** 在一个报文里往后读。[start] 是报文的开头（压缩指针里的偏移从它算起），[end] 是报文的结尾。 */
    private class Reader(private val buf: ByteArray, private val start: Int, private val end: Int) {

        var at: Int = start

        val remaining: Int get() = end - at

        /**
         * 读一个名字，读完以后 [at] 停在它在原地的结尾之后。读不懂返回 null。
         *
         * 压缩指针（最高两位是 11，后面 14 位是报文里的偏移）让名字的后一半接到报文里别处去读。
         * 怎么保证停得下来:
         * - 每次跳转都必须落在"这一段开始读的位置"之前。这样每段的起点一次比一次靠前，
         *   成环的指针（指向自己、两个互相指、指回前面再读回来）第一次绕回来就不满足，直接算读不懂。
         * - 跳转的次数另有上限（[MAX_POINTER_HOPS]），名字的总长度有上限（255 字节）。
         * - 循环本身的轮数也写死了上限。
         */
        fun name(): String? {
            val out = StringBuilder()
            var cursor = at
            var segmentStart = at
            var resume = -1
            var wireLength = 1
            var hops = 0
            for (step in 0 until MAX_NAME_STEPS) {
                if (cursor >= end) return null
                val size = u8(buf, cursor)
                when (size and POINTER_TAG) {
                    0 -> {
                        if (size == 0) {
                            at = if (resume >= 0) resume else cursor + 1
                            return if (out.isEmpty()) "." else out.toString()
                        }
                        if (end - cursor - 1 < size) return null
                        wireLength += size + 1
                        if (wireLength > MAX_NAME_WIRE) return null
                        if (out.isNotEmpty()) out.append('.')
                        appendLabel(out, cursor + 1, size)
                        cursor += size + 1
                    }
                    POINTER_TAG -> {
                        if (end - cursor < 2) return null
                        val target = start + (((size and 0x3F) shl 8) or u8(buf, cursor + 1))
                        if (target >= segmentStart) return null
                        hops++
                        if (hops > MAX_POINTER_HOPS) return null
                        if (resume < 0) resume = cursor + 2
                        cursor = target
                        segmentStart = target
                    }
                    // 最高两位是 01 或 10: 保留的写法，没有定义。
                    else -> return null
                }
            }
            return null
        }

        private fun appendLabel(out: StringBuilder, from: Int, size: Int) {
            for (i in from until from + size) {
                val c = u8(buf, i)
                when {
                    c in 'A'.code..'Z'.code -> out.append((c + ('a'.code - 'A'.code)).toChar())
                    c in 0x21..0x7E && c != '.'.code && c != '\\'.code -> out.append(c.toChar())
                    else -> {
                        out.append('\\')
                        out.append('0' + c / 100).append('0' + c / 10 % 10).append('0' + c % 10)
                    }
                }
            }
        }
    }
}
