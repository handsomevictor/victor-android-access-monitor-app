package io.github.handsomevictor.accessmonitor.core.net

import io.github.handsomevictor.accessmonitor.core.net.NetSamples.ascii
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.hex
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.ip
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.string
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress

/** 域名的检查和地址的文字写法。 */
class HostnamesTest {

    // ---------------------------------------------------------------- 域名

    @Test
    fun `合规矩的域名 - 变成小写，去掉末尾的一个点`() {
        assertEquals("example.com", Hostnames.normalize("example.com"))
        assertEquals("example.com", Hostnames.normalize("EXAMPLE.Com"))
        assertEquals("example.com", Hostnames.normalize("example.com."))
        assertEquals("a-b_c.x1.example.org", Hostnames.normalize("A-b_C.X1.example.ORG"))
        assertEquals("xn--fsq.example.com", Hostnames.normalize("xn--fsq.example.com"))
        // 只有一段的名字（内网的主机名）可以；开头是数字的段可以，只要最后一段不全是数字。
        assertEquals("localhost", Hostnames.normalize("localhost"))
        assertEquals("1.2.3.example", Hostnames.normalize("1.2.3.example"))
        assertEquals("example.c0m", Hostnames.normalize("example.c0m"))
    }

    @Test
    fun `不合规矩的 - 空的、有空段、有别的字符、最后一段全是数字`() {
        for (bad in listOf(
            "",
            ".",
            "..",
            ".example.com",
            "example..com",
            "example.com..",
            "exa mple.com",
            "example.com/path",
            "example.com:443",
            "user@example.com",
            "*.example.com",
            "例子.example.com",
            "\u00e9xample.com",
            "example.com\u0000",
            "192.0.2.1",
            "example.123",
            "12345",
            "[2001:db8::1]",
        )) {
            assertNull(Hostnames.normalize(bad), bad)
        }
    }

    @Test
    fun `长度 - 一段最多 63，总长最多 253`() {
        assertEquals(63 + 4, Hostnames.normalize("a".repeat(63) + ".com")!!.length)
        assertNull(Hostnames.normalize("a".repeat(64) + ".com"))
        val longest = "a".repeat(63) + "." + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(61)
        assertEquals(253, longest.length)
        assertEquals(longest, Hostnames.normalize(longest))
        assertEquals(longest, Hostnames.normalize("$longest."))
        assertNull(Hostnames.normalize(longest + "d"))
        assertNull(Hostnames.normalize("x".repeat(2000)))
    }

    @Test
    fun `按字节读 - 只看给的那一段；范围不对是没有`() {
        val bytes = ascii("xxexample.comyy")
        assertEquals("example.com", Hostnames.normalize(bytes, 2, 11))
        assertNull(Hostnames.normalize(bytes, 2, 20))
        assertNull(Hostnames.normalize(bytes, -1, 3))
        assertNull(Hostnames.normalize(bytes, 2, 0))
        assertNull(Hostnames.normalize(hex("65 ff 2e 63 6f 6d"), 0, 6))
    }

    @Test
    fun `任意文字和字节都不抛异常；合规矩的名字再检查一遍还是它自己`() {
        PropTest.forAll(Arb.string(0..80), NetSamples.bytes(0..80)) { text, bytes ->
            Hostnames.normalize(bytes, 0, bytes.size)
            val normalized = Hostnames.normalize(text)
            if (normalized != null) assertEquals(normalized, Hostnames.normalize(normalized))
        }
        PropTest.forAll(NetSamples.hostname) { host ->
            assertEquals(host, Hostnames.normalize(host))
            assertEquals(host, Hostnames.normalize(host.uppercase() + "."))
        }
    }

    // ---------------------------------------------------------------- 地址

    @Test
    fun `地址的文字写法 - IPv4 点分十进制，IPv6 按 RFC 5952 缩写`() {
        assertEquals("192.0.2.1", ip("192.0.2.1").toString())
        assertEquals("0.0.0.0", IpAddress.of(ByteArray(4)).toString())
        assertEquals("255.255.255.255", IpAddress.of(hex("ffffffff")).toString())
        // RFC 5952 第 4 节的规矩: 小写、不写前面的 0、最长的一串 0 缩成两个冒号、单独一组 0 不缩、一样长取前面的。
        val cases = mapOf(
            "20010db8000000000000000000000001" to "2001:db8::1",
            "00000000000000000000000000000000" to "::",
            "00000000000000000000000000000001" to "::1",
            "20010db8000000000000000000000000" to "2001:db8::",
            "20010db8000000010001000100010001" to "2001:db8:0:1:1:1:1:1",
            "20010db8000000000001000000000001" to "2001:db8::1:0:0:1",
            "20010000000000010000000000000001" to "2001:0:0:1::1",
            "20010db80000000000010000000000ab" to "2001:db8::1:0:0:ab",
            "20010db885a3000000008a2e03707334" to "2001:db8:85a3::8a2e:370:7334",
            "0001000200030004000500060007abcd" to "1:2:3:4:5:6:7:abcd",
            "00000000000000000000ffffc0000201" to "::ffff:c000:201",
            "00010000000000000000000000000000" to "1::",
        )
        for ((bytes, text) in cases) assertEquals(text, IpAddress.of(hex(bytes)).toString(), bytes)
    }

    @Test
    fun `地址的文字写法读回去是同一个地址`() {
        PropTest.forAll(NetSamples.ipv4Address, NetSamples.ipv6Address) { v4, v6 ->
            for (address in listOf(v4, v6)) {
                val text = address.toString()
                assertEquals(text, text.lowercase())
                // 用标准库读回去对照。IPv4 映射的 IPv6 地址（::ffff:a.b.c.d）标准库会读成 4 个字节，这里只比后 4 个字节。
                val back = InetAddress.getByName(text).address
                val bytes = address.toByteArray()
                assertTrue(back.contentEquals(bytes) || back.contentEquals(bytes.copyOfRange(12, 16)), text)
            }
        }
    }

    @Test
    fun `地址 - 只有 4 个或 16 个字节的才是；相等按内容算，IPv4 和 IPv6 不相等`() {
        assertNull(IpAddress.of(ByteArray(0)))
        assertNull(IpAddress.of(ByteArray(5)))
        assertNull(IpAddress.of(ByteArray(10), 8, 4))
        assertNull(IpAddress.of(ByteArray(10), -1, 4))
        val v4 = IpAddress.of(hex("aa c0000201 bb"), 1, 4)!!
        assertEquals(ip("192.0.2.1"), v4)
        assertEquals(ip("192.0.2.1").hashCode(), v4.hashCode())
        assertFalse(v4.isIpv6)
        assertEquals(4, v4.size)
        val mapped = IpAddress.of(hex("00000000000000000000ffffc0000201"))!!
        assertTrue(mapped.isIpv6)
        assertEquals(16, mapped.size)
        assertNotEquals(v4, mapped)
        assertFalse(v4.equals("192.0.2.1"))
        // 拿出来的字节是拷贝，改它不影响地址。
        v4.toByteArray()[0] = 0
        assertEquals("192.0.2.1", v4.toString())
        val target = ByteArray(6)
        v4.copyInto(target, 1)
        assertEquals("00c000020100", Octets.of(target).toString())
    }
}
