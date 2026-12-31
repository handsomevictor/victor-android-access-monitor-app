package io.github.handsomevictor.accessmonitor.core.net

/**
 * 从明文 HTTP/1.x 请求的开头取 `Host` 头。
 *
 * 请求的样子: 第一行是 `方法 目标 HTTP/1.1`，后面每行一个头（`名字: 值`），空行结束。
 *
 * 做法: 把收到的字节留一份（最多 [maxBytes]），每凑齐一行就看一行。每个字节只扫一遍，和分成多少段到达无关。
 * - 第一行还没收全时，只要已经看得出不是 HTTP（开头不是认识的方法、有不可见的字节），马上说"不是"。
 * - 第一行必须是 `认识的方法 + 空格 + … + 空格 + HTTP/1.0 或 HTTP/1.1`。
 * - 之后找名字是 `host` 的头（不分大小写），取它的值: 去掉两边的空白和后面的端口。
 *
 * 结论:
 * - [Sniffed.Found]: 取到了，并且是一个合规矩的域名。
 * - [Sniffed.NoHost]: 是 HTTP 请求，但到空行都没有 Host 头，或者 Host 写的不是域名（IP 地址、空的、乱码）。
 * - [Sniffed.NotMatched]: 不是 HTTP/1.x 请求。
 * - [Sniffed.TooLong]: 开头像 HTTP，但收满 [maxBytes] 还没有结论。
 *
 * 不处理的: HTTP/2 的明文连接、请求行里写完整网址而没有 Host 头的请求（结论是没有域名）。
 */
class HttpHostSniffer(private val maxBytes: Int = DEFAULT_MAX_BYTES) : StreamSniffer {

    override var result: Sniffed = Sniffed.NeedMore
        private set

    private var buffer: ByteArray = EMPTY
    private var size = 0

    /** 当前这一行从哪开始；下一个要扫的字节。 */
    private var lineStart = 0
    private var scanAt = 0
    private var requestLineSeen = false

    override fun feed(buf: ByteArray, offset: Int, length: Int): Sniffed {
        if (result !== Sniffed.NeedMore || !inRange(buf, offset, length)) return result
        val take = minOf(length, maxBytes - size)
        if (take > 0) {
            if (buffer.size < size + take) {
                buffer = buffer.copyOf(minOf(maxBytes, maxOf(size + take, buffer.size * 2, INITIAL_BUFFER)))
            }
            buf.copyInto(buffer, size, offset, offset + take)
            size += take
        }
        result = scan()
        // 留的那一份已经满了还没有结论: 后面的字节不会再看，放弃。
        if (result === Sniffed.NeedMore && size >= maxBytes) result = Sniffed.TooLong
        if (result !== Sniffed.NeedMore) buffer = EMPTY
        return result
    }

    private fun scan(): Sniffed {
        while (scanAt < size) {
            val value = buffer[scanAt]
            if (value == LF) {
                // 行尾可以是 CR LF，也容忍只有 LF。
                val lineEnd = if (scanAt > lineStart && buffer[scanAt - 1] == CR) scanAt - 1 else scanAt
                val verdict = if (requestLineSeen) headerLine(lineStart, lineEnd) else requestLine(lineEnd)
                scanAt++
                lineStart = scanAt
                if (verdict !== Sniffed.NeedMore) return verdict
            } else {
                // 请求行里只会有可见的 ASCII 字符和空格（行尾的 CR 除外）。别的字节一出现就不是 HTTP。
                if (!requestLineSeen && value != CR && (value < SPACE || value > TILDE)) return Sniffed.NotMatched
                scanAt++
            }
        }
        if (!requestLineSeen && !startsLikeMethod()) return Sniffed.NotMatched
        return Sniffed.NeedMore
    }

    /** 已经收到的开头，是不是某个"方法 + 空格"的开头（或者已经包含了它）。 */
    private fun startsLikeMethod(): Boolean {
        for (method in METHODS) {
            val compare = minOf(size, method.size)
            var same = true
            for (i in 0 until compare) {
                if (buffer[i] != method[i]) {
                    same = false
                    break
                }
            }
            if (same) return true
        }
        return false
    }

    /** 第一行（从 0 到 [end]）。 */
    private fun requestLine(end: Int): Sniffed {
        requestLineSeen = true
        val method = METHODS.firstOrNull { matches(0, it) } ?: return Sniffed.NotMatched
        // 方法之后至少还要有一个字符的目标、一个空格和版本。
        if (end - method.size < 1 + VERSIONS[0].size) return Sniffed.NotMatched
        for (version in VERSIONS) {
            if (matches(end - version.size, version)) return Sniffed.NeedMore
        }
        return Sniffed.NotMatched
    }

    private fun headerLine(start: Int, end: Int): Sniffed {
        // 空行: 头结束了，没有 Host。
        if (start == end) return Sniffed.NoHost
        if (end - start < HOST_PREFIX.size) return Sniffed.NeedMore
        for (i in HOST_PREFIX.indices) {
            if (lower(buffer[start + i]) != HOST_PREFIX[i]) return Sniffed.NeedMore
        }
        // 值: 去掉两边的空格和制表符。
        var from = start + HOST_PREFIX.size
        var to = end
        while (from < to && blank(buffer[from])) from++
        while (to > from && blank(buffer[to - 1])) to--
        // 方括号开头的是 IPv6 地址，不是域名。
        if (from == to || buffer[from] == BRACKET) return Sniffed.NoHost
        // 去掉端口: 最后一个冒号之后必须全是数字。
        var colon = -1
        for (i in from until to) {
            if (buffer[i] == COLON) colon = i
        }
        if (colon >= 0) {
            for (i in colon + 1 until to) {
                if (buffer[i] < ZERO || buffer[i] > NINE) return Sniffed.NoHost
            }
            to = colon
        }
        val host = Hostnames.normalize(buffer, from, to - from) ?: return Sniffed.NoHost
        return Sniffed.Found(host, HostSource.HTTP_HOST)
    }

    private fun matches(at: Int, expected: ByteArray): Boolean {
        if (at < 0 || at + expected.size > size) return false
        for (i in expected.indices) {
            if (buffer[at + i] != expected[i]) return false
        }
        return true
    }

    private fun lower(value: Byte): Byte = if (value >= UPPER_A && value <= UPPER_Z) (value + CASE_GAP).toByte() else value

    private fun blank(value: Byte): Boolean = value == SPACE || value == TAB

    companion object {
        /**
         * 最多留这么多字节。常见的服务器对整个请求头的上限也是 8 KB 左右；
         * Host 通常是第一个头，到这里还没出现的不再找。
         */
        const val DEFAULT_MAX_BYTES: Int = 8 * 1024

        private const val INITIAL_BUFFER = 512
        private const val LF: Byte = 0x0A
        private const val CR: Byte = 0x0D
        private const val TAB: Byte = 0x09
        private const val SPACE: Byte = 0x20
        private const val TILDE: Byte = 0x7E
        private const val COLON: Byte = 0x3A
        private const val BRACKET: Byte = 0x5B
        private const val ZERO: Byte = 0x30
        private const val NINE: Byte = 0x39
        private const val UPPER_A: Byte = 0x41
        private const val UPPER_Z: Byte = 0x5A
        private const val CASE_GAP = 0x20
        private val EMPTY = ByteArray(0)

        private fun ascii(text: String): ByteArray = ByteArray(text.length) { text[it].code.toByte() }

        /** 认识的方法，后面带着那个空格。 */
        private val METHODS: List<ByteArray> =
            listOf("GET ", "POST ", "HEAD ", "PUT ", "DELETE ", "OPTIONS ", "PATCH ", "CONNECT ", "TRACE ").map(::ascii)

        /** 请求行的结尾，前面带着那个空格。两个一样长。 */
        private val VERSIONS: List<ByteArray> = listOf(" HTTP/1.1", " HTTP/1.0").map(::ascii)

        private val HOST_PREFIX: ByteArray = ascii("host:")
    }
}
