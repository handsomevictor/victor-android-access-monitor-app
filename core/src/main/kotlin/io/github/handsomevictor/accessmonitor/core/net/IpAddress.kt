package io.github.handsomevictor.accessmonitor.core.net

/**
 * 一个 IPv4 或 IPv6 地址，不可变。
 *
 * 没有用 `java.net.InetAddress`: 它的相等不分"IPv4 地址"和"映射成 IPv6 的 IPv4 地址"，
 * 按名字构造时还可能去查 DNS。这里只是 4 个或 16 个字节。
 *
 * 逐包处理的路径不建这个对象（地址留在包的数组里，按偏移读）；
 * 它用在 DNS 解析的结果、连接记录和测试里。
 */
class IpAddress private constructor(private val bytes: ByteArray) {

    val isIpv6: Boolean get() = bytes.size == IPV6_LENGTH

    /** 4 或 16。 */
    val size: Int get() = bytes.size

    fun toByteArray(): ByteArray = bytes.copyOf()

    fun copyInto(target: ByteArray, at: Int) {
        bytes.copyInto(target, at)
    }

    override fun equals(other: Any?): Boolean = other is IpAddress && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    /**
     * 文字写法。IPv4 是点分十进制。IPv6 按 RFC 5952: 十六进制小写、每组不写前面的 0、
     * 最长的一串全 0 的组（至少两组，一样长时取靠前的）缩成 `::`。
     * 同一个地址只有一种写法，所以可以直接拿来当合并连接时的键、存进数据库。
     */
    override fun toString(): String = if (isIpv6) ipv6Text() else ipv4Text()

    private fun ipv4Text(): String {
        val out = StringBuilder(15)
        for (i in 0 until IPV4_LENGTH) {
            if (i > 0) out.append('.')
            out.append(bytes[i].toInt() and 0xFF)
        }
        return out.toString()
    }

    private fun ipv6Text(): String {
        val groups = IntArray(IPV6_GROUPS) { u16(bytes, it * 2) }
        // 找最长的一串 0。
        var bestStart = -1
        var bestLength = 0
        var runStart = -1
        for (i in 0..IPV6_GROUPS) {
            if (i < IPV6_GROUPS && groups[i] == 0) {
                if (runStart < 0) runStart = i
            } else if (runStart >= 0) {
                if (i - runStart > bestLength) {
                    bestStart = runStart
                    bestLength = i - runStart
                }
                runStart = -1
            }
        }
        if (bestLength < 2) bestStart = -1

        val out = StringBuilder(39)
        var i = 0
        while (i < IPV6_GROUPS) {
            if (i == bestStart) {
                out.append("::")
                i += bestLength
            } else {
                if (out.isNotEmpty() && out[out.length - 1] != ':') out.append(':')
                out.append(Integer.toHexString(groups[i]))
                i++
            }
        }
        return out.toString()
    }

    companion object {
        const val IPV4_LENGTH: Int = 4
        const val IPV6_LENGTH: Int = 16
        private const val IPV6_GROUPS = 8

        /** 从 [bytes] 的一段读一个地址。长度不是 4 或 16、范围不在数组里时返回 null。 */
        fun of(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): IpAddress? {
            if (length != IPV4_LENGTH && length != IPV6_LENGTH) return null
            if (!inRange(bytes, offset, length)) return null
            return IpAddress(bytes.copyOfRange(offset, offset + length))
        }

        /**
         * 读文字写法的地址。[toString] 写出来的都读得回来（连接记录存进数据库的就是那种写法）。
         * 读不懂的返回 null，不抛异常；只看字符，不查 DNS。
         *
         * - IPv4: 四段十进制，每段 0 到 255，不能有多余的前导 0。
         * - IPv6: 十六进制的组（大小写都行，每组 1 到 4 位），最多一处 `::`。
         *   不认末尾带 IPv4 的写法、带 `%` 的范围和方括号: [toString] 不会写出这些。
         */
        fun parse(text: String): IpAddress? = if (text.indexOf(':') >= 0) parseIpv6(text) else parseIpv4(text)

        private fun parseIpv4(text: String): IpAddress? {
            if (text.length > IPV4_MAX_TEXT) return null
            val bytes = ByteArray(IPV4_LENGTH)
            var index = 0
            // 当前这一段的值。-1: 这一段还没有数字。
            var value = -1
            for (c in text) {
                if (c == '.') {
                    if (value < 0 || index == IPV4_LENGTH - 1) return null
                    bytes[index++] = value.toByte()
                    value = -1
                } else {
                    if (c !in '0'..'9') return null
                    // 已经是 0 了后面还有数字: 多余的前导 0。
                    if (value == 0) return null
                    value = (if (value < 0) 0 else value * 10) + (c - '0')
                    if (value > 0xFF) return null
                }
            }
            if (value < 0 || index != IPV4_LENGTH - 1) return null
            bytes[index] = value.toByte()
            return IpAddress(bytes)
        }

        private fun parseIpv6(text: String): IpAddress? {
            if (text.length > IPV6_MAX_TEXT) return null
            val gap = text.indexOf("::")
            // 第二处 `::`（三个冒号连着也算）。
            if (gap >= 0 && text.indexOf("::", gap + 1) >= 0) return null
            val head = groups(if (gap < 0) text else text.substring(0, gap)) ?: return null
            val tail = if (gap < 0) IntArray(0) else groups(text.substring(gap + 2)) ?: return null
            val written = head.size + tail.size
            // 没有 `::` 时必须正好 8 组；有的话它至少顶一组。
            if (if (gap < 0) written != IPV6_GROUPS else written >= IPV6_GROUPS) return null
            val bytes = ByteArray(IPV6_LENGTH)
            for (i in head.indices) putU16(bytes, i * 2, head[i])
            for (i in tail.indices) putU16(bytes, (IPV6_GROUPS - tail.size + i) * 2, tail[i])
            return IpAddress(bytes)
        }

        /** 用冒号隔开的几组十六进制数。空的文字是 0 组；有一组读不懂就是 null。 */
        private fun groups(text: String): IntArray? {
            if (text.isEmpty()) return IntArray(0)
            val parts = text.split(':')
            val values = IntArray(parts.size)
            for (i in parts.indices) {
                val part = parts[i]
                if (part.isEmpty() || part.length > IPV6_GROUP_DIGITS) return null
                var value = 0
                for (c in part) {
                    val digit = Character.digit(c, 16)
                    // 只认 ASCII 的十六进制数字: Character.digit 也认全角数字。
                    if (digit < 0 || c.code > 0x7F) return null
                    value = (value shl 4) or digit
                }
                values[i] = value
            }
            return values
        }

        private const val IPV4_MAX_TEXT = 15
        private const val IPV6_MAX_TEXT = 39
        private const val IPV6_GROUP_DIGITS = 4
    }
}
