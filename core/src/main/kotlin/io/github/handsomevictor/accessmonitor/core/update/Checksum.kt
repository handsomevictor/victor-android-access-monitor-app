package io.github.handsomevictor.accessmonitor.core.update

import java.io.InputStream
import java.security.MessageDigest

/** 更新包的校验（见 docs/RELEASE.md 的"应用内更新"）。 */
object Checksum {

    private const val SHA256_HEX_LENGTH = 64
    private const val BUFFER_SIZE = 64 * 1024
    private val HEX = Regex("[0-9a-fA-F]{$SHA256_HEX_LENGTH}")

    /** 读完 [input] 并返回它的 SHA-256（十六进制小写）。不关闭 [input]。 */
    fun sha256Hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        var read = input.read(buffer)
        while (read >= 0) {
            digest.update(buffer, 0, read)
            read = input.read(buffer)
        }
        return toHex(digest.digest())
    }

    fun sha256Hex(bytes: ByteArray): String = toHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /**
     * 从 `.sha256` 文件的内容里取出校验值。
     *
     * 接受两种写法: 只有一个校验值，或者 `校验值  文件名`（`sha256sum` 的输出）。
     * 写法不对时返回 null。
     */
    fun parseSha256File(text: String): String? {
        val first = text.trim().split(Regex("\\s+"), limit = 2).first()
        return if (HEX.matches(first)) first.lowercase() else null
    }

    /** [input] 的内容和 [expectedHex] 是否一致。[expectedHex] 写法不对时算不一致。 */
    fun verify(input: InputStream, expectedHex: String): Boolean {
        if (!HEX.matches(expectedHex)) return false
        // 用固定时间的比较: 虽然这里不涉及秘密，但这是校验摘要的标准做法。
        return MessageDigest.isEqual(
            sha256Hex(input).toByteArray(Charsets.US_ASCII),
            expectedHex.lowercase().toByteArray(Charsets.US_ASCII),
        )
    }

    private fun toHex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val value = byte.toInt() and 0xff
            out.append(Character.forDigit(value ushr 4, 16)).append(Character.forDigit(value and 0x0f, 16))
        }
        return out.toString()
    }
}
