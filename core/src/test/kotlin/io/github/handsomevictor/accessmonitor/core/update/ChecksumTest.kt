package io.github.handsomevictor.accessmonitor.core.update

import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.byte
import io.kotest.property.arbitrary.byteArray
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.string
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChecksumTest {

    private val files: Arb<ByteArray> = Arb.byteArray(Arb.int(1..3000), Arb.byte())

    @Test
    fun `PT-18 文件被改动任意一个字节，校验都失败`() {
        PropTest.forAll(files, Arb.int(0..Int.MAX_VALUE), Arb.int(1..255)) { original, position, delta ->
            val expected = Checksum.sha256Hex(original)
            assertTrue(Checksum.verify(original.inputStream(), expected))

            val changed = original.copyOf()
            val index = position % changed.size
            changed[index] = (changed[index] + delta).toByte()
            assertFalse(Checksum.verify(changed.inputStream(), expected))
        }
    }

    @Test
    fun `PT-18 多一个字节或少一个字节，校验都失败`() {
        PropTest.forAll(files, Arb.byte()) { original, extra ->
            val expected = Checksum.sha256Hex(original)
            assertFalse(Checksum.verify((original + extra).inputStream(), expected))
            assertFalse(Checksum.verify(original.copyOf(original.size - 1).inputStream(), expected))
        }
    }

    @Test
    fun `按流计算和一次算完的结果一样，大文件也一样`() {
        val large = ByteArray(200_000) { (it * 31).toByte() }
        assertEquals(Checksum.sha256Hex(large), Checksum.sha256Hex(large.inputStream()))
        PropTest.forAll(files) { bytes ->
            assertEquals(Checksum.sha256Hex(bytes), Checksum.sha256Hex(bytes.inputStream()))
        }
    }

    @Test
    fun `已知的校验值`() {
        // SHA-256 的标准测试向量。
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            Checksum.sha256Hex(ByteArray(0)),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Checksum.sha256Hex("abc".toByteArray()),
        )
    }

    @Test
    fun `校验值不分大小写，写法不对算不一致`() {
        val bytes = "abc".toByteArray()
        val hex = Checksum.sha256Hex(bytes)
        assertTrue(Checksum.verify(bytes.inputStream(), hex.uppercase()))
        assertFalse(Checksum.verify(bytes.inputStream(), ""))
        assertFalse(Checksum.verify(bytes.inputStream(), hex.dropLast(1)))
        assertFalse(Checksum.verify(bytes.inputStream(), hex + "0"))
        assertFalse(Checksum.verify(bytes.inputStream(), " $hex"))
        assertFalse(Checksum.verify(bytes.inputStream(), "z" + hex.drop(1)))
        // 64 位里任何一位不同都算不一致，包括最后一位。
        for (i in hex.indices) {
            val other = if (hex[i] == '0') '1' else '0'
            assertFalse(Checksum.verify(bytes.inputStream(), hex.replaceRange(i, i + 1, other.toString())), "第 $i 位")
        }
    }

    @Test
    fun `解析 sha256 文件的两种写法`() {
        val hex = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertEquals(hex, Checksum.parseSha256File(hex))
        assertEquals(hex, Checksum.parseSha256File("$hex\n"))
        assertEquals(hex, Checksum.parseSha256File("$hex  access-monitor-0.3.1.apk\n"))
        assertEquals(hex, Checksum.parseSha256File("  ${hex.uppercase()} *file.apk"))
        assertNull(Checksum.parseSha256File(""))
        assertNull(Checksum.parseSha256File("not a checksum"))
        assertNull(Checksum.parseSha256File(hex.dropLast(2)))
        assertNull(Checksum.parseSha256File("file.apk $hex"))
    }

    @Test
    fun `任意文字都不会让解析抛异常`() {
        PropTest.forAll(Arb.string(0..100)) { text ->
            Checksum.parseSha256File(text)
        }
    }
}
