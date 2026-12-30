package io.github.handsomevictor.accessmonitor.core.format

import io.github.handsomevictor.accessmonitor.core.testing.Generators
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.long
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ByteFormatTest {

    private val anyBytes: Arb<Long> = Arb.choice(Generators.bytes, Arb.long(0L..Long.MAX_VALUE), Arb.long(0L..2_000_000L))

    /** 格式化结果代表的数值，单位是"十分之一字节"，用来比较大小。 */
    private fun magnitude(quantity: ByteQuantity): Double {
        var scale = 1.0
        repeat(quantity.unit.ordinal) { scale *= 1000.0 }
        return (quantity.whole + (quantity.tenth ?: 0) / 10.0) * scale
    }

    @Test
    fun `PT-20 任意非负字节数都能格式化，结果的写法合理`() {
        PropTest.forAll(anyBytes) { bytes ->
            val quantity = ByteFormat.format(bytes)
            assertTrue(quantity.whole >= 0)
            if (quantity.unit != ByteUnit.TB) assertTrue(quantity.whole < 1000, quantity.toString())
            // 小于 10 的显示一位小数，其余不显示；字节不显示小数。
            if (quantity.unit == ByteUnit.B) {
                assertEquals(null, quantity.tenth)
            } else {
                assertEquals(quantity.whole < 10, quantity.tenth != null, quantity.toString())
                assertTrue(quantity.whole >= 1, quantity.toString())
            }
            assertTrue((quantity.tenth ?: 0) in 0..9)
            // 四舍五入的误差不超过显示精度的一半。
            val error = Math.abs(magnitude(quantity) - bytes)
            val step = magnitude(quantity.copy(whole = if (quantity.tenth == null) 1 else 0, tenth = quantity.tenth?.let { 1 }))
            assertTrue(error <= step / 2 * 1.000001, "$bytes -> $quantity")
        }
    }

    @Test
    fun `PT-20 字节数越大，单位不会变小，显示的数值也不会变小`() {
        PropTest.forAll(anyBytes, anyBytes) { x, y ->
            val small = ByteFormat.format(minOf(x, y))
            val large = ByteFormat.format(maxOf(x, y))
            assertTrue(small.unit <= large.unit, "$small / $large")
            assertTrue(magnitude(small) <= magnitude(large), "$small / $large")
        }
    }

    @Test
    fun `常见的数值`() {
        val expected = mapOf(
            0L to "0 B",
            1L to "1 B",
            999L to "999 B",
            1_000L to "1.0 KB",
            1_049L to "1.0 KB",
            1_050L to "1.1 KB",
            9_949L to "9.9 KB",
            9_950L to "10 KB",
            10_499L to "10 KB",
            10_500L to "11 KB",
            999_499L to "999 KB",
            999_500L to "1.0 MB",
            1_500_000L to "1.5 MB",
            10_000_000L to "10 MB",
            120_000_000L to "120 MB",
            999_999_999L to "1.0 GB",
            2_340_000_000L to "2.3 GB",
            1_000_000_000_000L to "1.0 TB",
            5_000_000_000_000_000L to "5000 TB",
        )
        for ((bytes, text) in expected) assertEquals(text, ByteFormat.format(bytes).toString(), "$bytes")
    }

    @Test
    fun `界面上的写法 - 数字和单位之间是不换行空格，别的一个字不差`() {
        assertEquals("32\u00A0MB", ByteFormat.format(32_000_000).display())
        assertEquals("1.5\u00A0GB", ByteFormat.format(1_500_000_000).display())
        assertEquals("0\u00A0B", ByteFormat.format(0).display())
        PropTest.forAll(anyBytes) { bytes ->
            val quantity = ByteFormat.format(bytes)
            val shown = quantity.display()
            // 只有那一个空格换了: 折行时单位不会单独掉到下一行。
            assertEquals(quantity.toString(), shown.replace('\u00A0', ' '))
            assertTrue(' ' !in shown, shown)
            assertEquals(1, shown.count { it == '\u00A0' })
        }
    }

    @Test
    fun `负数当成 0`() {
        assertEquals("0 B", ByteFormat.format(-1).toString())
        assertEquals("0 B", ByteFormat.format(Long.MIN_VALUE).toString())
    }

    @Test
    fun `最大的数不溢出`() {
        assertEquals("9223372 TB", ByteFormat.format(Long.MAX_VALUE).toString())
    }
}
