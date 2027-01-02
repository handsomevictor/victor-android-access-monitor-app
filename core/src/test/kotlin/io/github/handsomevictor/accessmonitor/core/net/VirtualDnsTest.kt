package io.github.handsomevictor.accessmonitor.core.net

import io.github.handsomevictor.accessmonitor.core.net.NetSamples.ip
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.list
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 配给 VPN 的虚拟域名服务器地址: 哪些流量是发给它的、哪些端口转发、往外接时选哪个真实的服务器。 */
class VirtualDnsTest {

    private val v4 = ip("10.215.173.2")
    private val v6 = ip("fd00:215:173::2")
    private val dual = VirtualDns(v4.toByteArray(), v6.toByteArray())
    private val v4Only = VirtualDns(v4.toByteArray(), null)

    // ---------------------------------------------------------------- 是不是虚拟地址

    @Test
    fun `是不是虚拟地址 - 只认配的那两个，一个字节不同都不算`() {
        assertTrue(dual.isVirtual(v4.toByteArray()))
        assertTrue(dual.isVirtual(v6.toByteArray()))
        assertFalse(dual.isVirtual(ip("10.215.173.1").toByteArray()))
        assertFalse(dual.isVirtual(ip("10.215.173.3").toByteArray()))
        assertFalse(dual.isVirtual(ip("11.215.173.2").toByteArray()))
        assertFalse(dual.isVirtual(ip("192.0.2.53").toByteArray()))
        assertFalse(dual.isVirtual(ip("fd00:215:173::1").toByteArray()))
        assertFalse(dual.isVirtual(ip("fd00:215:173::102").toByteArray()))
        assertFalse(dual.isVirtual(ip("2001:db8::2").toByteArray()))
    }

    @Test
    fun `是不是虚拟地址 - 网卡上没配 IPv6 时，IPv6 的地址都不算`() {
        assertTrue(v4Only.isVirtual(v4.toByteArray()))
        assertFalse(v4Only.isVirtual(v6.toByteArray()))
    }

    @Test
    fun `是不是虚拟地址 - 直接在包的数组里按偏移比`() {
        val buf = ByteArray(64) { 0x55 }
        v4.copyInto(buf, 16)
        v6.copyInto(buf, 40)
        assertTrue(dual.isVirtual(buf, 16, 4))
        assertTrue(dual.isVirtual(buf, 40, 16))
        // 偏一个字节就不是。
        assertFalse(dual.isVirtual(buf, 15, 4))
        assertFalse(dual.isVirtual(buf, 41, 16))
    }

    @Test
    fun `是不是虚拟地址 - 长度不对、范围不在数组里都不算，不抛异常`() {
        val bytes = v4.toByteArray()
        assertFalse(dual.isVirtual(ByteArray(0)))
        assertFalse(dual.isVirtual(bytes.copyOf(3)))
        assertFalse(dual.isVirtual(bytes.copyOf(5)))
        assertFalse(dual.isVirtual(bytes, 1, 4))
        assertFalse(dual.isVirtual(bytes, -1, 4))
        assertFalse(dual.isVirtual(bytes, 0, -4))
        assertFalse(dual.isVirtual(bytes, Int.MAX_VALUE, 4))
        assertFalse(dual.isVirtual(v6.toByteArray(), 8, 16))
    }

    @Test
    fun `配的地址长度不对 - 建不出来`() {
        assertThrows(IllegalArgumentException::class.java) { VirtualDns(ByteArray(3), null) }
        assertThrows(IllegalArgumentException::class.java) { VirtualDns(ByteArray(16), null) }
        assertThrows(IllegalArgumentException::class.java) { VirtualDns(ByteArray(4), ByteArray(4)) }
    }

    @Test
    fun `建好以后改动传进来的数组 - 不影响它`() {
        val bytes = v4.toByteArray()
        val dns = VirtualDns(bytes, null)
        bytes[3] = 9
        assertTrue(dns.isVirtual(v4.toByteArray()))
        assertFalse(dns.isVirtual(bytes))
    }

    // ---------------------------------------------------------------- 哪些端口转发

    @Test
    fun `UDP - 只有 53 端口转发，虚拟地址的别的端口不通，别的地址不归它管`() {
        assertEquals(VirtualDns.Verdict.FORWARD, dual.udp(v4.toByteArray(), 0, 4, 53))
        assertEquals(VirtualDns.Verdict.FORWARD, dual.udp(v6.toByteArray(), 0, 16, 53))
        for (port in listOf(0, 52, 54, 123, 443, 853, 5353, 0xFFFF)) {
            assertEquals(VirtualDns.Verdict.REFUSE, dual.udp(v4.toByteArray(), 0, 4, port), "端口 $port")
            assertEquals(VirtualDns.Verdict.REFUSE, dual.udp(v6.toByteArray(), 0, 16, port), "端口 $port")
        }
        // 真实的服务器地址: 不管哪个端口，照原样转发，不归这里管。
        for (port in listOf(53, 853, 443)) {
            assertEquals(VirtualDns.Verdict.NOT_VIRTUAL, dual.udp(ip("192.0.2.53").toByteArray(), 0, 4, port))
            assertEquals(VirtualDns.Verdict.NOT_VIRTUAL, dual.udp(ip("2001:db8::53").toByteArray(), 0, 16, port))
        }
    }

    @Test
    fun `TCP - 53 和 853 端口转发，虚拟地址的别的端口不通，别的地址不归它管`() {
        for (port in listOf(53, 853)) {
            assertEquals(VirtualDns.Verdict.FORWARD, dual.tcp(v4.toByteArray(), port))
            assertEquals(VirtualDns.Verdict.FORWARD, dual.tcp(v6.toByteArray(), port))
        }
        for (port in listOf(0, 80, 443, 854, 5353, 0xFFFF)) {
            assertEquals(VirtualDns.Verdict.REFUSE, dual.tcp(v4.toByteArray(), port), "端口 $port")
            assertEquals(VirtualDns.Verdict.REFUSE, dual.tcp(v6.toByteArray(), port), "端口 $port")
        }
        for (port in listOf(53, 853, 443)) {
            assertEquals(VirtualDns.Verdict.NOT_VIRTUAL, dual.tcp(ip("192.0.2.53").toByteArray(), port))
            assertEquals(VirtualDns.Verdict.NOT_VIRTUAL, dual.tcp(ip("2001:db8::53").toByteArray(), port))
        }
        // 网卡上没配 IPv6: 发往那个 IPv6 地址的不归它管（那种包本来也进不来）。
        assertEquals(VirtualDns.Verdict.NOT_VIRTUAL, v4Only.tcp(v6.toByteArray(), 53))
        assertEquals(VirtualDns.Verdict.NOT_VIRTUAL, v4Only.udp(v6.toByteArray(), 0, 16, 53))
    }

    @Test
    fun `端口可以换 - 测试里用别的端口代替 53 和 853`() {
        val dns = VirtualDns(v4.toByteArray(), null, plainPort = 5300, tlsPort = 8530)
        assertEquals(VirtualDns.Verdict.FORWARD, dns.udp(v4.toByteArray(), 0, 4, 5300))
        assertEquals(VirtualDns.Verdict.REFUSE, dns.udp(v4.toByteArray(), 0, 4, 53))
        assertEquals(VirtualDns.Verdict.REFUSE, dns.udp(v4.toByteArray(), 0, 4, 8530))
        assertEquals(VirtualDns.Verdict.FORWARD, dns.tcp(v4.toByteArray(), 5300))
        assertEquals(VirtualDns.Verdict.FORWARD, dns.tcp(v4.toByteArray(), 8530))
        assertEquals(VirtualDns.Verdict.REFUSE, dns.tcp(v4.toByteArray(), 853))
    }

    @Test
    fun `PT-63 任意的地址和端口 - 不是虚拟地址的永远不归它管；是的话要么转发要么不通`() {
        PropTest.forAll(Arb.choice(NetSamples.ipv4Address, NetSamples.ipv6Address), NetSamples.port) { address, port ->
            val bytes = address.toByteArray()
            val virtual = address == v4 || address == v6
            assertEquals(virtual, dual.isVirtual(bytes))
            val udp = dual.udp(bytes, 0, bytes.size, port)
            val tcp = dual.tcp(bytes, port)
            if (virtual) {
                assertEquals(if (port == 53) VirtualDns.Verdict.FORWARD else VirtualDns.Verdict.REFUSE, udp)
                assertEquals(if (port == 53 || port == 853) VirtualDns.Verdict.FORWARD else VirtualDns.Verdict.REFUSE, tcp)
            } else {
                assertEquals(VirtualDns.Verdict.NOT_VIRTUAL, udp)
                assertEquals(VirtualDns.Verdict.NOT_VIRTUAL, tcp)
            }
        }
    }

    // ---------------------------------------------------------------- 选哪个真实的服务器

    private val a4 = ip("192.0.2.1")
    private val b4 = ip("198.51.100.1")
    private val a6 = ip("2001:db8::1")
    private val b6 = ip("2001:db8::2")

    private fun pick(servers: List<IpAddress>, ipv4: Boolean, ipv6: Boolean): IpAddress? =
        VirtualDns.pick(servers, ipv4Usable = ipv4, ipv6Usable = ipv6) { it.isIpv6 }

    @Test
    fun `选服务器 - 底下那张网有 IPv4 时用第一个 IPv4 的，不管它排在第几`() {
        assertEquals(a4, pick(listOf(a4, b4), ipv4 = true, ipv6 = false))
        assertEquals(a4, pick(listOf(a6, a4, b4, b6), ipv4 = true, ipv6 = true))
        assertEquals(b4, pick(listOf(a6, b6, b4), ipv4 = true, ipv6 = true))
    }

    @Test
    fun `选服务器 - 只有 IPv6 的网用第一个 IPv6 的`() {
        assertEquals(a6, pick(listOf(a6, b6), ipv4 = false, ipv6 = true))
        assertEquals(a6, pick(listOf(a4, a6, b6), ipv4 = false, ipv6 = true))
    }

    @Test
    fun `选服务器 - 有 IPv4 的网只给了 IPv6 的服务器，用 IPv6 的`() {
        assertEquals(a6, pick(listOf(a6, b6), ipv4 = true, ipv6 = true))
    }

    @Test
    fun `选服务器 - 没有一个服务器的地址族是确定能用的，也拿第一个试，不白白丢掉查询`() {
        assertEquals(a6, pick(listOf(a6, b6), ipv4 = true, ipv6 = false))
        assertEquals(a4, pick(listOf(a4, b4), ipv4 = false, ipv6 = true))
        assertEquals(b6, pick(listOf(b6, a4), ipv4 = false, ipv6 = false))
    }

    @Test
    fun `选服务器 - 一个都没给就没有`() {
        assertNull(pick(emptyList(), ipv4 = true, ipv6 = true))
        assertNull(pick(emptyList(), ipv4 = false, ipv6 = false))
    }

    @Test
    fun `选服务器 - 返回的就是列表里的那个对象`() {
        val servers = listOf(ip("2001:db8::1"), ip("192.0.2.1"))
        assertSame(servers[1], pick(servers, ipv4 = true, ipv6 = true))
    }

    @Test
    fun `PT-63 选服务器 - 任意的列表，选出来的一定在列表里，能用的地址族里最靠前的那个优先`() {
        val servers = Arb.list(Arb.choice(NetSamples.ipv4Address, NetSamples.ipv6Address), 0..6)
        PropTest.forAll(servers, Arb.boolean(), Arb.boolean()) { list, ipv4, ipv6 ->
            val picked = pick(list, ipv4, ipv6)
            // 有服务器就一定选得出一个，没有才是 null。
            assertEquals(list.isEmpty(), picked == null)
            if (picked != null) {
                assertTrue(list.any { it === picked })
                val firstV4 = list.firstOrNull { !it.isIpv6 }
                val firstV6 = list.firstOrNull { it.isIpv6 }
                when {
                    ipv4 && firstV4 != null -> assertSame(firstV4, picked)
                    ipv6 && firstV6 != null -> assertSame(firstV6, picked)
                    else -> assertSame(list.first(), picked)
                }
            }
        }
    }
}
