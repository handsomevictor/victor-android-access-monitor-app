package io.github.handsomevictor.accessmonitor.core.update

import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.string
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppVersionTest {

    /** 数字取自很小的范围，让"相等"和"只差一段"的情况经常出现。 */
    private val versions: Arb<AppVersion> = arbitrary {
        val part = Arb.choice(Arb.int(0..3), Arb.int(0..99))
        AppVersion(Arb.choice(Arb.int(0..3), Arb.int(0..AppVersion.MAX_MAJOR)).bind(), part.bind(), part.bind())
    }

    private fun sign(value: Int): Int = Integer.signum(value)

    @Test
    fun `PT-17 版本比较是全序 - 自反和反对称`() {
        PropTest.forAll(versions, versions) { a, b ->
            assertEquals(0, a.compareTo(a))
            assertEquals(sign(a.compareTo(b)), -sign(b.compareTo(a)))
            // 比较结果为 0 当且仅当两个版本相等。
            assertEquals(a == b, a.compareTo(b) == 0)
        }
    }

    @Test
    fun `PT-17 版本比较是全序 - 传递`() {
        PropTest.forAll(versions, versions, versions) { a, b, c ->
            val (x, y, z) = listOf(a, b, c).sorted()
            assertTrue(x <= y && y <= z && x <= z)
            if (a <= b && b <= c) assertTrue(a <= c)
            if (a.compareTo(b) == 0) assertEquals(sign(a.compareTo(c)), sign(b.compareTo(c)))
        }
    }

    @Test
    fun `PT-17 版本的大小顺序和 versionCode 的大小顺序一致`() {
        PropTest.forAll(versions, versions) { a, b ->
            assertEquals(sign(a.compareTo(b)), sign(a.versionCode.compareTo(b.versionCode)))
        }
    }

    @Test
    fun `写成文字再解析得到原来的版本`() {
        PropTest.forAll(versions) { version ->
            assertEquals(version, AppVersion.parse(version.toString()))
            assertEquals(version, AppVersion.parse("v$version"))
        }
    }

    @Test
    fun `从 versionCode 还原得到原来的版本，范围之外的不认`() {
        PropTest.forAll(versions) { version ->
            assertEquals(version, AppVersion.ofVersionCode(version.versionCode))
        }
        assertEquals(AppVersion(0, 0, 0), AppVersion.ofVersionCode(0))
        for (code in listOf(-1L, Long.MIN_VALUE, Long.MAX_VALUE, AppVersion(AppVersion.MAX_MAJOR, 99, 99).versionCode + 1)) {
            assertEquals(null, AppVersion.ofVersionCode(code))
        }
    }

    @Test
    fun `任意字符串都不会让解析抛异常`() {
        PropTest.forAll(Arb.string(0..20)) { text ->
            AppVersion.parse(text)
        }
    }

    @Test
    fun `例子`() {
        assertEquals(AppVersion(0, 3, 1), AppVersion.parse("0.3.1"))
        assertEquals(AppVersion(0, 3, 1), AppVersion.parse("v0.3.1"))
        assertEquals(301L, AppVersion(0, 3, 1).versionCode)
        assertEquals(10_000L, AppVersion(1, 0, 0).versionCode)
        assertEquals("12.0.7", AppVersion(12, 0, 7).toString())
        assertTrue(AppVersion(0, 10, 0) > AppVersion(0, 9, 99))
        assertTrue(AppVersion(1, 0, 0) > AppVersion(0, 99, 99))
        // 只差最后一位: 应用内更新最常比的就是这种。
        assertTrue(AppVersion(0, 1, 1) > AppVersion(0, 1, 0))
        assertTrue(AppVersion(0, 1, 0) < AppVersion(0, 1, 1))
        assertEquals(0, AppVersion(0, 1, 1).compareTo(AppVersion(0, 1, 1)))
        assertNotNull(AppVersion.parse("99999.99.99"))
    }

    @Test
    fun `写法不对的都不接受`() {
        val bad = listOf(
            "", "1", "1.2", "1.2.3.4", "1.2.x", "v", "V1.2.3", "1.2.3-beta", "1.2.3 ", " 1.2.3", "1..3",
            "-1.2.3", "1.100.0", "1.0.100", "100000.0.0", "m1", "1.2.3\n", "١.٢.٣",
        )
        for (text in bad) assertNull(AppVersion.parse(text), "「$text」")
    }

    @Test
    fun `数字超出范围时不能构造`() {
        assertThrows(IllegalArgumentException::class.java) { AppVersion(-1, 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { AppVersion(0, 100, 0) }
        assertThrows(IllegalArgumentException::class.java) { AppVersion(0, 0, 100) }
        assertThrows(IllegalArgumentException::class.java) { AppVersion(100_000, 0, 0) }
    }
}
