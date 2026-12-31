package io.github.handsomevictor.accessmonitor.core.net

// 网络字节序（大端）的读写。包里所有解析都直接在调用方的数组上按偏移读，不拷贝、不建对象。
// 这几个函数不检查范围: 调用前先用 inRange 或自己的长度判断确认过。

internal fun u8(buf: ByteArray, at: Int): Int = buf[at].toInt() and 0xFF

internal fun u16(buf: ByteArray, at: Int): Int = (u8(buf, at) shl 8) or u8(buf, at + 1)

internal fun u32(buf: ByteArray, at: Int): Long = (u16(buf, at).toLong() shl 16) or u16(buf, at + 2).toLong()

internal fun putU16(buf: ByteArray, at: Int, value: Int) {
    buf[at] = (value ushr 8).toByte()
    buf[at + 1] = value.toByte()
}

internal fun putU32(buf: ByteArray, at: Int, value: Long) {
    putU16(buf, at, (value ushr 16).toInt() and 0xFFFF)
    putU16(buf, at + 2, value.toInt() and 0xFFFF)
}

/** [offset] 起的 [length] 个字节是不是都在数组里。写成减法是为了 `offset + length` 溢出时也判得对。 */
internal fun inRange(buf: ByteArray, offset: Int, length: Int): Boolean =
    offset >= 0 && length >= 0 && offset <= buf.size - length

/**
 * 一段不可变的字节。
 *
 * 数组放进 data class 里比不了相等（比的是引用），所以包一层: 相等和哈希按内容算。
 * 只用在方便测试和构造的不可变表示里（[Packet]）；逐包处理的路径不用它。
 */
class Octets private constructor(private val bytes: ByteArray) {

    val size: Int get() = bytes.size

    /** 第 [index] 个字节，0 到 255。 */
    operator fun get(index: Int): Int = bytes[index].toInt() and 0xFF

    fun toByteArray(): ByteArray = bytes.copyOf()

    fun copyInto(target: ByteArray, at: Int) {
        bytes.copyInto(target, at)
    }

    override fun equals(other: Any?): Boolean = other is Octets && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    /** 十六进制小写，给测试失败时的输出看。 */
    override fun toString(): String {
        val out = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            out.append(Character.forDigit(value ushr 4, 16)).append(Character.forDigit(value and 0x0F, 16))
        }
        return out.toString()
    }

    companion object {
        val EMPTY: Octets = Octets(ByteArray(0))

        /** 拷贝一份 [bytes] 里的一段。范围不在数组里时抛 [IllegalArgumentException]: 这是写代码时的错误，不是输入的问题。 */
        fun of(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Octets {
            require(inRange(bytes, offset, length)) { "范围不在数组里" }
            return if (length == 0) EMPTY else Octets(bytes.copyOfRange(offset, offset + length))
        }
    }
}
