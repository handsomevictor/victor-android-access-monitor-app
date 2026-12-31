package io.github.handsomevictor.accessmonitor.core.net

/** 一条连接的域名是从哪里知道的。 */
enum class HostSource {
    /** DNS 应答里这个 IP 对应的名字（按时间和 IP 关联，是推断）。 */
    DNS,

    /** TLS 握手里的 SNI。 */
    SNI,

    /** 明文 HTTP 请求的 Host 头。 */
    HTTP_HOST,

    /** 不知道域名，只有 IP。 */
    NONE,
}

/**
 * 域名的基本检查。SNI 和 HTTP 的 Host 都是对方随便填的字节，拿来显示之前先过这一关；
 * 不合规矩的当作没有，不显示一个可能是乱码的名字。
 */
object Hostnames {

    /** 域名最长这么多个字符（不算末尾的点）。 */
    const val MAX_LENGTH: Int = 253

    /** 一段（两个点之间）最长这么多个字符。 */
    const val MAX_LABEL: Int = 63

    /**
     * 把 [buf] 里的一段字节读成域名: 合规矩的返回小写的写法（去掉末尾的一个点），不合规矩的返回 null。
     *
     * 规矩:
     * - 总长 1 到 253，每段 1 到 63。
     * - 只有字母、数字、连字符、下划线（真实的主机名里有带下划线的）。非 ASCII 的字节不行:
     *   国际化域名在这两处都应该是 `xn--` 开头的写法。
     * - 最后一段不能全是数字: 那是 IPv4 地址，不是域名。
     */
    fun normalize(buf: ByteArray, offset: Int, length: Int): String? {
        if (!inRange(buf, offset, length)) return null
        var size = length
        if (size > 0 && buf[offset + size - 1] == DOT) size--
        if (size < 1 || size > MAX_LENGTH) return null

        val out = StringBuilder(size)
        var labelLength = 0
        var labelAllDigits = true
        for (i in 0 until size) {
            val c = buf[offset + i].toInt()
            if (c == DOT.toInt()) {
                if (labelLength == 0) return null
                labelLength = 0
                labelAllDigits = true
                out.append('.')
            } else {
                val lower = if (c in 'A'.code..'Z'.code) c + ('a'.code - 'A'.code) else c
                val digit = lower in '0'.code..'9'.code
                if (!digit && lower !in 'a'.code..'z'.code && lower != '-'.code && lower != '_'.code) return null
                if (++labelLength > MAX_LABEL) return null
                if (!digit) labelAllDigits = false
                out.append(lower.toChar())
            }
        }
        // 最后一段是空的（去掉一个点以后末尾还有点）或者全是数字。
        if (labelLength == 0 || labelAllDigits) return null
        return out.toString()
    }

    /** 同上，输入是文字。有 ASCII 以外的字符时返回 null。 */
    fun normalize(text: String): String? {
        if (text.length > MAX_LENGTH + 1) return null
        val bytes = ByteArray(text.length)
        for (i in text.indices) {
            val c = text[i].code
            if (c > 0x7F) return null
            bytes[i] = c.toByte()
        }
        return normalize(bytes, 0, bytes.size)
    }

    private const val DOT: Byte = 0x2E
}
