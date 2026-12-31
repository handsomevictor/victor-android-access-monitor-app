package io.github.handsomevictor.accessmonitor.core.net

import io.github.handsomevictor.accessmonitor.core.net.NetSamples.hex
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.string
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** 把文字写法的地址读回来（连接记录存进数据库的是文字）。 */
class IpAddressParseTest {

    private fun bytesOf(text: String): String? = IpAddress.parse(text)?.let { Octets.of(it.toByteArray()).toString() }

    @Test
    fun `IPv4 - 四段十进制`() {
        assertEquals("c0000201", bytesOf("192.0.2.1"))
        assertEquals("00000000", bytesOf("0.0.0.0"))
        assertEquals("ffffffff", bytesOf("255.255.255.255"))
        assertEquals("c6336402", bytesOf("198.51.100.2"))
        assertEquals("cb00710a", bytesOf("203.0.113.10"))
    }

    @Test
    fun `IPv4 - 段数不对、超过 255、有前导 0、有别的字符都读不懂`() {
        val bad = listOf(
            "", ".", "192.0.2", "192.0.2.", ".192.0.2.1", "192.0.2.1.", "192.0.2.1.5", "192..2.1", "192.0.2.256", "192.0.2.1000",
            "192.0.2.01", "00.0.0.0", "192.0.2.-1", "192.0.2.a", "192.0.2.1 ", " 192.0.2.1", "192,0,2,1", "example.com",
            "1921680201", "192.0.2.１", "9999999999999999",
        )
        for (text in bad) assertNull(IpAddress.parse(text), text)
    }

    @Test
    fun `IPv6 - 完整的写法、缩写、大小写`() {
        assertEquals("20010db8000000000000000000000001", bytesOf("2001:db8::1"))
        assertEquals("20010db8000000000000000000000001", bytesOf("2001:0db8:0000:0000:0000:0000:0000:0001"))
        assertEquals("20010db8000000000000000000000001", bytesOf("2001:DB8::1"))
        assertEquals("00000000000000000000000000000000", bytesOf("::"))
        assertEquals("00000000000000000000000000000001", bytesOf("::1"))
        assertEquals("20010db8000000000000000000000000", bytesOf("2001:db8::"))
        assertEquals("20010db8000100000000000000020003", bytesOf("2001:db8:1::2:3"))
        // `::` 只顶一组也读得懂（规范的写法不会这样写）。
        assertEquals("00010002000300040005000600070000", bytesOf("1:2:3:4:5:6:7::"))
        assertEquals("00000002000300040005000600070008", bytesOf("::2:3:4:5:6:7:8"))
        assertEquals("ffffffffffffffffffffffffffffffff", bytesOf("ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff"))
    }

    @Test
    fun `IPv6 - 组数不对、两处缩写、一组太长、别的写法都读不懂`() {
        val bad = listOf(
            ":", ":::", "1:2:3:4:5:6:7", "1:2:3:4:5:6:7:8:9", "1:2:3:4:5:6:7:8::", "::1:2:3:4:5:6:7:8", "2001:db8::1::2", "2001::db8::",
            ":2001:db8::1", "2001:db8::1:", "2001:db8:::1", "12345::1", "2001:db8::g", "2001:db8::1%eth0", "[2001:db8::1]",
            "::ffff:192.0.2.1", "2001:db8::1 ", "2001:db8::１", "2001:0db8:0000:0000:0000:0000:0000:00001",
        )
        for (text in bad) assertNull(IpAddress.parse(text), text)
    }

    @Test
    fun `映射成 IPv6 的 IPv4 地址读回来仍然是 16 个字节，和 IPv4 的那个不相等`() {
        val mapped = IpAddress.of(hex("00000000000000000000ffffc0000201"))!!
        assertEquals("::ffff:c000:201", mapped.toString())
        assertEquals(mapped, IpAddress.parse("::ffff:c000:201"))
    }

    @Test
    fun `写出来的都读得回来`() {
        PropTest.forAll(Arb.choice(NetSamples.ipv4Address, NetSamples.ipv6Address)) { address ->
            assertEquals(address, IpAddress.parse(address.toString()))
        }
    }

    @Test
    fun `任意文字都不抛异常；读得懂的再写出来、再读回来是同一个地址`() {
        // 一半是任意文字，一半只用地址里会出现的字符（这样才经常碰上"差一点就对"的写法）。
        val addressLike = Arb.list(Arb.element("0123456789abcdefABCDEF:.".toList()), 0..45).map { it.joinToString("") }
        val texts = Arb.choice(Arb.string(0..45), addressLike)
        PropTest.forAll(texts) { text ->
            val parsed = IpAddress.parse(text)
            if (parsed != null) assertEquals(parsed, IpAddress.parse(parsed.toString()))
        }
    }
}
