package io.github.handsomevictor.accessmonitor.core.net

import io.github.handsomevictor.accessmonitor.core.net.NatTable.Recorded
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.ip
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicReference

/** NAT 会话表（PT-13）。 */
class NatTableTest {

    private val remote = ip("192.0.2.10").toByteArray()
    private val other = ip("198.51.100.20").toByteArray()
    private val remote6 = ip("2001:db8::10").toByteArray()
    private val other6 = ip("2001:db8::20").toByteArray()

    /** 两种地址各一个远端，配一个同一种地址的"别的远端"。 */
    private val families: List<Pair<ByteArray, ByteArray>> = listOf(remote to other, remote6 to other6)

    /** App 发给 [to] 的一个 TCP 包: `A:sourcePort → to:remotePort`。 */
    private fun outbound(to: ByteArray, sourcePort: Int, remotePort: Int, flags: Int = TcpFlags.ACK): ByteArray {
        val address = IpAddress.of(to)!!
        val layer: IpLayer = if (address.isIpv6) Ipv6Layer(ip("2001:db8::2"), address) else Ipv4Layer(ip("10.0.0.2"), address)
        return Packet(layer, TcpLayer(sourcePort, remotePort, flags = flags)).toBytes()
    }

    /** 代理回给 App 的一个 TCP 包: `A:P → to:sourcePort`。 */
    private fun inbound(to: ByteArray, sourcePort: Int): ByteArray = outbound(to, PROXY_PORT, sourcePort)

    private fun parsed(bytes: ByteArray): PacketHeader = PacketHeader().also { it.parse(bytes, 0, bytes.size) }

    /** 造一个出方向的包去查，默认刷新活动时间。 */
    private fun NatTable.outboundPort(to: ByteArray, sourcePort: Int, remotePort: Int, nowMs: Long): Int {
        val packet = outbound(to, sourcePort, remotePort)
        return lookupOutbound(packet, parsed(packet), nowMs)
    }

    // ---------------------------------------------------------------- 例子

    @Test
    fun `记录、查询、删除`() {
        val table = NatTable()
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 40000, nowMs = 0))
        assertEquals(Recorded.NEW, table.record(remote, 40000, 443, nowMs = 0))
        assertEquals(443, table.lookup(remote, 40000, nowMs = 1))
        assertEquals(1, table.size)
        // 同一个源端口连到别的地址、别的源端口连到同一个地址，都是另一条。
        assertEquals(NatTable.NOT_FOUND, table.lookup(other, 40000, nowMs = 1))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 40001, nowMs = 1))
        assertTrue(table.remove(remote, 40000))
        assertFalse(table.remove(remote, 40000))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 40000, nowMs = 1))
        assertEquals(0, table.size)
    }

    @Test
    fun `同一个源端口连到不同的地址 - 各记各的，互不影响`() {
        val table = NatTable()
        assertEquals(Recorded.NEW, table.record(remote, 40000, 443, nowMs = 0))
        assertEquals(Recorded.NEW, table.record(other, 40000, 80, nowMs = 0))
        assertEquals(Recorded.NEW, table.record(remote6, 40000, 8443, nowMs = 0))
        assertEquals(443, table.lookup(remote, 40000, nowMs = 1))
        assertEquals(80, table.lookup(other, 40000, nowMs = 1))
        assertEquals(8443, table.lookup(remote6, 40000, nowMs = 1))
    }

    @Test
    fun `IPv4 地址和后 4 个字节相同的 IPv6 地址是两条`() {
        val table = NatTable()
        val v4 = ip("198.51.100.1").toByteArray()
        // 前 12 个字节全 0、后 4 个字节和上面一样的 IPv6 地址。
        val v6 = ByteArray(12) + v4
        assertEquals(Recorded.NEW, table.record(v4, 5000, 80, nowMs = 0))
        assertEquals(NatTable.NOT_FOUND, table.lookup(v6, 5000, nowMs = 0))
        assertEquals(Recorded.NEW, table.record(v6, 5000, 443, nowMs = 0))
        assertEquals(80, table.lookup(v4, 5000, nowMs = 0))
        assertEquals(443, table.lookup(v6, 5000, nowMs = 0))
        // 只有前 8 个字节不同、只有后 8 个字节不同的地址也分得开。
        val high = ip("2001:db8:0:1::10").toByteArray()
        val low = ip("2001:db8::1:0:0:10").toByteArray()
        assertEquals(Recorded.NEW, table.record(remote6, 5000, 1, nowMs = 0))
        assertEquals(NatTable.NOT_FOUND, table.lookup(high, 5000, nowMs = 0))
        assertEquals(NatTable.NOT_FOUND, table.lookup(low, 5000, nowMs = 0))
    }

    @Test
    fun `同一个键、另一个远端端口 - 冲突，已有的不动`() {
        val table = NatTable(idleTimeoutMs = 100)
        assertEquals(Recorded.NEW, table.record(remote, 40000, 443, nowMs = 0))
        assertEquals(Recorded.CONFLICT, table.record(remote, 40000, 80, nowMs = 50))
        assertEquals(443, table.lookup(remote, 40000, nowMs = 50))
        // 冲突的那次不算活动: 到 101 时已经过期（最后活动还是 0）。
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 40000, nowMs = 101))
        // 过期以后同一个键可以记新的。
        assertEquals(Recorded.NEW, table.record(remote, 40000, 80, nowMs = 101))
        assertEquals(80, table.lookup(remote, 40000, nowMs = 101))
        assertEquals(1, table.size)
        // 删掉以后也可以。
        assertTrue(table.remove(remote, 40000))
        assertEquals(Recorded.NEW, table.record(remote, 40000, 8080, nowMs = 102))
    }

    @Test
    fun `过期 - 超过时间没有活动的查不到，刷新过的还在`() {
        val table = NatTable(idleTimeoutMs = 100)
        table.record(remote, 1, 443, nowMs = 0)
        table.record(remote, 2, 443, nowMs = 0)
        table.record(remote, 3, 443, nowMs = 0)
        // 正好到时间还不算过期，多 1 毫秒才算。
        assertEquals(443, table.lookup(remote, 1, nowMs = 100))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 101))
        // 三种刷新: 再记一次、查的时候刷新、普通的查（不刷新）。
        assertEquals(Recorded.REFRESHED, table.record(remote, 1, 443, nowMs = 60))
        assertEquals(443, table.lookup(remote, 2, nowMs = 60, refresh = true))
        assertEquals(443, table.lookup(remote, 3, nowMs = 60))
        assertEquals(443, table.lookup(remote, 1, nowMs = 160))
        assertEquals(443, table.lookup(remote, 2, nowMs = 160))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 3, nowMs = 160))
        // 过期的还占着位置，回收以后才腾出来。
        assertEquals(3, table.size)
        assertEquals(1, table.expire(nowMs = 160))
        assertEquals(2, table.size)
        assertEquals(0, table.expire(nowMs = 160))
        assertEquals(2, table.expire(nowMs = 161))
        assertEquals(0, table.size)
    }

    @Test
    fun `时间往回走、两个时间离得极远时不会算错`() {
        val table = NatTable(idleTimeoutMs = 100)
        table.record(remote, 1, 443, nowMs = 1000)
        // 时间往回走: 不算过期，最后活动时间也不会被改早。
        assertEquals(443, table.lookup(remote, 1, nowMs = 500, refresh = true))
        assertEquals(Recorded.REFRESHED, table.record(remote, 1, 443, nowMs = 0))
        assertEquals(443, table.lookup(remote, 1, nowMs = 1100))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 1101))
        // 减法会溢出的两个时间。
        table.record(remote, 2, 443, nowMs = Long.MIN_VALUE)
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 2, nowMs = Long.MAX_VALUE))
        assertEquals(443, table.lookup(remote, 2, nowMs = Long.MIN_VALUE + 100))
    }

    @Test
    fun `满了 - 先回收过期的；都还活着就拒绝新的，不挤掉已有的`() {
        val table = NatTable(capacity = 2, idleTimeoutMs = 100)
        assertEquals(Recorded.NEW, table.record(remote, 1, 443, nowMs = 0))
        assertEquals(Recorded.NEW, table.record(remote, 2, 443, nowMs = 50))
        assertEquals(Recorded.FULL, table.record(remote, 3, 443, nowMs = 60))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 3, nowMs = 60))
        assertEquals(443, table.lookup(remote, 1, nowMs = 60))
        assertEquals(443, table.lookup(remote, 2, nowMs = 60))
        // 满的时候，已有的会话照样可以刷新。
        assertEquals(Recorded.REFRESHED, table.record(remote, 2, 443, nowMs = 60))
        // 第一条过期以后，新的记得进去（记的时候顺手回收了）。
        assertEquals(Recorded.NEW, table.record(remote, 3, 80, nowMs = 120))
        assertEquals(2, table.size)
        assertEquals(80, table.lookup(remote, 3, nowMs = 120))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 120))
        table.clear()
        assertEquals(0, table.size)
        assertEquals(Recorded.NEW, table.record(remote, 9, 80, nowMs = 120))
    }

    @Test
    fun `地址的长度不对、端口超出范围 - 不记，也查不到`() {
        val table = NatTable()
        assertNull(table.record(ByteArray(5), 1, 2, nowMs = 0))
        assertNull(table.record(ByteArray(0), 1, 2, nowMs = 0))
        assertNull(table.record(remote, -1, 2, nowMs = 0))
        assertNull(table.record(remote, 1, 65536, nowMs = 0))
        assertEquals(0, table.size)
        assertEquals(NatTable.NOT_FOUND, table.lookup(ByteArray(15), 1, nowMs = 0))
        assertFalse(table.remove(ByteArray(3), 1))
        // 最大的端口可以。
        assertEquals(Recorded.NEW, table.record(remote, 65535, 65535, nowMs = 0))
        assertEquals(65535, table.lookup(remote, 65535, nowMs = 0))
        assertEquals(Recorded.NEW, table.record(remote, 0, 0, nowMs = 0))
        assertEquals(0, table.lookup(remote, 0, nowMs = 0))
    }

    @Test
    fun `按包记录和查询 - 不能处理的包不记`() {
        val table = NatTable()
        val packet = Packet(Ipv6Layer(ip("2001:db8::2"), ip("2001:db8::10")), TcpLayer(40000, 443, flags = TcpFlags.SYN)).toBytes()
        val header = PacketHeader().also { it.parse(packet, 0, packet.size) }
        assertEquals(Recorded.NEW, table.recordOutbound(packet, header, nowMs = 0))
        assertEquals(Recorded.REFRESHED, table.recordOutbound(packet, header, nowMs = 1))
        assertEquals(443, table.lookup(remote6, 40000, nowMs = 2))

        // 代理的回包: 目的是 R:sp。
        val reply = Packet(Ipv6Layer(ip("2001:db8::2"), ip("2001:db8::10")), TcpLayer(8123, 40000)).toBytes()
        val replyHeader = PacketHeader().also { it.parse(reply, 0, reply.size) }
        assertEquals(443, table.lookupInbound(reply, replyHeader, nowMs = 3))
        // 没有记过的。
        val stray = Packet(Ipv6Layer(ip("2001:db8::2"), ip("2001:db8::10")), TcpLayer(8123, 40001)).toBytes()
        assertEquals(NatTable.NOT_FOUND, table.lookupInbound(stray, PacketHeader().also { it.parse(stray, 0, stray.size) }, nowMs = 3))

        val fragment = Packet(Ipv4Layer(ip("10.0.0.2"), ip("192.0.2.10")), TcpLayer(1, 2)).toBytes().also { putU16(it, 6, 0x2000) }
        val fragmentHeader = PacketHeader().also { it.parse(fragment, 0, fragment.size) }
        assertNull(table.recordOutbound(fragment, fragmentHeader, nowMs = 0))
        assertEquals(NatTable.NOT_FOUND, table.lookupInbound(fragment, fragmentHeader, nowMs = 0))
        // 头不是对这个数组解析的（数组放不下）。
        assertNull(table.recordOutbound(packet.copyOf(20), header, nowMs = 0))
        assertEquals(NatTable.NOT_FOUND, table.lookupInbound(reply.copyOf(20), replyHeader, nowMs = 0))
        assertEquals(1, table.size)
    }

    @Test
    fun `容量、过期时间、停留时间必须大于 0`() {
        assertThrows(IllegalArgumentException::class.java) { NatTable(capacity = 0) }
        assertThrows(IllegalArgumentException::class.java) { NatTable(idleTimeoutMs = 0) }
        assertThrows(IllegalArgumentException::class.java) { NatTable(closeLingerMs = 0) }
        assertThrows(IllegalArgumentException::class.java) { NatTable(unansweredTimeoutMs = 0) }
        assertEquals(75_000L, NatTable.DEFAULT_UNANSWERED_TIMEOUT_MS)
        assertEquals(NatTable.DEFAULT_UNANSWERED_TIMEOUT_MS, NatTable().unansweredTimeoutMs)
        assertEquals(NatTable.DEFAULT_CAPACITY, NatTable().capacity)
        assertEquals(NatTable.DEFAULT_IDLE_TIMEOUT_MS, NatTable().idleTimeoutMs)
        assertEquals(30_000L, NatTable.DEFAULT_CLOSE_LINGER_MS)
        assertEquals(NatTable.DEFAULT_CLOSE_LINGER_MS, NatTable().closeLingerMs)
        assertEquals(4, NatTable.CLOSE_LINGER_CAP_FACTOR)
        assertEquals(120_000L, NatTable().closeLingerCapMs)
        assertEquals(28L, NatTable(closeLingerMs = 7).closeLingerCapMs)
    }

    // ---------------------------------------------------------------- 按出方向的包查

    @Test
    fun `按出方向的包查 - 查到记着的远端端口；没记过的包查不到，也不会多出一条会话`() {
        for ((address, elsewhere) in families) {
            val table = NatTable()
            val ack = outbound(address, 40000, 443)
            // 没有会话时，一个零散的 ACK 查不到，表里也不会因此多出一条。
            assertEquals(NatTable.NOT_FOUND, table.lookupOutbound(ack, parsed(ack), nowMs = 0))
            assertEquals(0, table.size)

            val syn = outbound(address, 40000, 443, flags = TcpFlags.SYN)
            assertEquals(Recorded.NEW, table.recordOutbound(syn, parsed(syn), nowMs = 0))
            assertEquals(443, table.lookupOutbound(ack, parsed(ack), nowMs = 1))
            val fin = outbound(address, 40000, 443, flags = TcpFlags.FIN or TcpFlags.ACK)
            assertEquals(443, table.lookupOutbound(fin, parsed(fin), nowMs = 2))
            // 查表不改包。
            assertEquals(outbound(address, 40000, 443).toList(), ack.toList())
            // 别的源端口、别的远端地址: 另一条流。
            assertEquals(NatTable.NOT_FOUND, table.outboundPort(address, 40001, 443, nowMs = 2))
            assertEquals(NatTable.NOT_FOUND, table.outboundPort(elsewhere, 40000, 443, nowMs = 2))
            assertEquals(1, table.size)
        }
    }

    @Test
    fun `按出方向的包查 - 目的端口和记着的不一样的查不到，也不算活动`() {
        for ((address, _) in families) {
            val table = NatTable(idleTimeoutMs = 100)
            assertEquals(Recorded.NEW, table.record(address, 40000, 443, nowMs = 0))
            // 同一个源端口、同一个远端地址、另一个目的端口: 是另一条连接的包。
            assertEquals(NatTable.NOT_FOUND, table.outboundPort(address, 40000, 80, nowMs = 60))
            assertEquals(NatTable.NOT_FOUND, table.outboundPort(address, 40000, 444, nowMs = 60))
            // 那两个包没有刷新这条会话: 最后活动还是 0，到 101 时已经过期。
            assertEquals(443, table.lookup(address, 40000, nowMs = 100))
            assertEquals(NatTable.NOT_FOUND, table.lookup(address, 40000, nowMs = 101))
        }
    }

    @Test
    fun `按出方向的包查 - 默认刷新活动时间，也可以不刷新；过期的查不到`() {
        val table = NatTable(idleTimeoutMs = 100)
        table.record(remote, 1, 443, nowMs = 0)
        table.record(remote, 2, 443, nowMs = 0)
        val first = outbound(remote, 1, 443)
        val second = outbound(remote, 2, 443)
        assertEquals(443, table.lookupOutbound(first, parsed(first), nowMs = 60))
        assertEquals(443, table.lookupOutbound(second, parsed(second), nowMs = 60, refresh = false))
        assertEquals(443, table.lookup(remote, 1, nowMs = 160))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 161))
        assertEquals(443, table.lookup(remote, 2, nowMs = 100))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 2, nowMs = 101))
        assertEquals(NatTable.NOT_FOUND, table.lookupOutbound(second, parsed(second), nowMs = 101))
        // 过期以后的那一次查询没有让它又活过来。
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 2, nowMs = 101))
    }

    @Test
    fun `按出方向的包查 - 不能处理的包查不到；UDP 的包和 TCP 的一样查`() {
        val table = NatTable()
        table.record(remote, 40000, 443, nowMs = 0)
        table.record(remote6, 40000, 443, nowMs = 0)
        val good = outbound(remote, 40000, 443)
        assertEquals(443, table.lookupOutbound(good, parsed(good), nowMs = 0))
        val good6 = outbound(remote6, 40000, 443)
        assertEquals(443, table.lookupOutbound(good6, parsed(good6), nowMs = 0))

        // 分片。
        val fragment = good.copyOf().also { putU16(it, 6, 0x2000) }
        assertEquals(PacketVerdict.FRAGMENT, parsed(fragment).verdict)
        assertEquals(NatTable.NOT_FOUND, table.lookupOutbound(fragment, parsed(fragment), nowMs = 0))
        // 上层不是 TCP 也不是 UDP: IPv4 的协议号、IPv6 的"下一个头"改成 ICMP 的。
        val icmp = good.copyOf().also { it[9] = 1 }
        assertEquals(PacketVerdict.UNSUPPORTED, parsed(icmp).verdict)
        assertEquals(NatTable.NOT_FOUND, table.lookupOutbound(icmp, parsed(icmp), nowMs = 0))
        val icmp6 = good6.copyOf().also { it[6] = 58 }
        assertEquals(PacketVerdict.UNSUPPORTED, parsed(icmp6).verdict)
        assertEquals(NatTable.NOT_FOUND, table.lookupOutbound(icmp6, parsed(icmp6), nowMs = 0))
        // 不完整的包。
        val truncated = PacketHeader().also { it.parse(good, 0, good.size - 1) }
        assertEquals(PacketVerdict.TRUNCATED, truncated.verdict)
        assertEquals(NatTable.NOT_FOUND, table.lookupOutbound(good, truncated, nowMs = 0))
        // 头不是对这个数组解析的（数组放不下）。
        assertEquals(NatTable.NOT_FOUND, table.lookupOutbound(good.copyOf(20), parsed(good), nowMs = 0))

        // 表不分协议: 地址和端口一样的 UDP 包查到的是同一条。
        val udp = Packet(Ipv4Layer(ip("10.0.0.2"), ip("192.0.2.10")), UdpLayer(40000, 443)).toBytes()
        assertEquals(443, table.lookupOutbound(udp, parsed(udp), nowMs = 0))
        assertEquals(2, table.size)
    }

    // ---------------------------------------------------------------- 关闭

    @Test
    fun `关闭 - 关闭中的会话三种查法都还查得到，包还能改写`() {
        for ((address, _) in families) {
            val table = NatTable(idleTimeoutMs = 1000, closeLingerMs = 30)
            val syn = outbound(address, 40000, 443, flags = TcpFlags.SYN)
            assertEquals(Recorded.NEW, table.recordOutbound(syn, parsed(syn), nowMs = 0))
            assertTrue(table.close(address, 40000, nowMs = 100))
            assertEquals(1, table.size)

            assertEquals(443, table.lookup(address, 40000, nowMs = 110))
            // 关闭以后还在路上的包: App 那边的 FIN，代理那边的回包。
            val fin = outbound(address, 40000, 443, flags = TcpFlags.FIN or TcpFlags.ACK)
            val finHeader = parsed(fin)
            assertEquals(443, table.lookupOutbound(fin, finHeader, nowMs = 110, refresh = false))
            assertTrue(NatRewriter.outbound(fin, finHeader, PROXY_PORT))
            val reply = inbound(address, 40000)
            val replyHeader = parsed(reply)
            val port = table.lookupInbound(reply, replyHeader, nowMs = 110)
            assertEquals(443, port)
            assertTrue(NatRewriter.inbound(reply, replyHeader, port))
            assertEquals(443, replyHeader.sourcePort)
        }
    }

    @Test
    fun `关闭 - 没有活动的话过了停留时间就过期，正好到时间还不算`() {
        for ((address, _) in families) {
            val table = NatTable(idleTimeoutMs = 1000, closeLingerMs = 30)
            table.record(address, 40000, 443, nowMs = 0)
            table.record(address, 40001, 443, nowMs = 0)
            assertTrue(table.close(address, 40000, nowMs = 100))
            assertEquals(443, table.lookup(address, 40000, nowMs = 130))
            assertEquals(NatTable.NOT_FOUND, table.lookup(address, 40000, nowMs = 131))
            assertEquals(NatTable.NOT_FOUND, table.outboundPort(address, 40000, 443, nowMs = 131))
            val reply = inbound(address, 40000)
            assertEquals(NatTable.NOT_FOUND, table.lookupInbound(reply, parsed(reply), nowMs = 131))
            // 过期以后的查询没有让它又活过来。
            assertEquals(NatTable.NOT_FOUND, table.lookup(address, 40000, nowMs = 131))
            // 没关的那条不受影响，还是按 idleTimeoutMs 算。
            assertEquals(443, table.lookup(address, 40001, nowMs = 1000))
            assertEquals(NatTable.NOT_FOUND, table.lookup(address, 40001, nowMs = 1001))
        }
    }

    @Test
    fun `关闭 - 停留时间从关闭和最后活动里晚的那个算起`() {
        val table = NatTable(idleTimeoutMs = 1000, closeLingerMs = 30)
        // 关闭之后还有活动: 从最后一次活动算起。
        table.record(remote, 1, 443, nowMs = 0)
        assertTrue(table.close(remote, 1, nowMs = 100))
        assertEquals(443, table.lookup(remote, 1, nowMs = 120, refresh = true))
        assertEquals(443, table.lookup(remote, 1, nowMs = 150))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 151))
        // 最后的活动在关闭之前: 从关闭算起。
        table.record(remote, 2, 443, nowMs = 0)
        assertEquals(443, table.lookup(remote, 2, nowMs = 90, refresh = true))
        assertTrue(table.close(remote, 2, nowMs = 100))
        assertEquals(443, table.lookup(remote, 2, nowMs = 130))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 2, nowMs = 131))
        // 不刷新的查询不算活动。
        table.record(remote, 3, 443, nowMs = 0)
        assertTrue(table.close(remote, 3, nowMs = 100))
        assertEquals(443, table.lookup(remote, 3, nowMs = 125))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 3, nowMs = 131))
        // 按包查的两种都算活动。
        table.record(remote, 4, 443, nowMs = 0)
        assertTrue(table.close(remote, 4, nowMs = 100))
        assertEquals(443, table.outboundPort(remote, 4, 443, nowMs = 120))
        assertEquals(443, table.lookup(remote, 4, nowMs = 150))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 4, nowMs = 151))
        table.record(remote, 5, 443, nowMs = 0)
        assertTrue(table.close(remote, 5, nowMs = 100))
        val reply = inbound(remote, 5)
        assertEquals(443, table.lookupInbound(reply, parsed(reply), nowMs = 120))
        assertEquals(443, table.lookup(remote, 5, nowMs = 150))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 5, nowMs = 151))
    }

    @Test
    fun `关闭 - 一直有活动也只留到关闭后 4 倍的停留时间`() {
        for ((address, _) in families) {
            val table = NatTable(idleTimeoutMs = 1000, closeLingerMs = 30)
            assertEquals(120L, table.closeLingerCapMs)
            table.record(address, 1, 443, nowMs = 0)
            assertTrue(table.close(address, 1, nowMs = 100))
            for (now in longArrayOf(125, 150, 175, 200)) assertEquals(443, table.lookup(address, 1, nowMs = now, refresh = true))
            // 正好到上限还在；多 1 毫秒就过期，哪怕 1 毫秒之前还有活动。
            assertEquals(443, table.lookup(address, 1, nowMs = 220, refresh = true))
            assertEquals(NatTable.NOT_FOUND, table.lookup(address, 1, nowMs = 221, refresh = true))
            assertEquals(NatTable.NOT_FOUND, table.outboundPort(address, 1, 443, nowMs = 221))
            assertEquals(1, table.expire(nowMs = 221))
            assertEquals(0, table.size)
        }
    }

    @Test
    fun `关闭 - 再关一次不重新计时`() {
        val table = NatTable(idleTimeoutMs = 1000, closeLingerMs = 30)
        // 第二次关闭不算活动，不把停留时间往后推。
        table.record(remote, 1, 443, nowMs = 0)
        assertTrue(table.close(remote, 1, nowMs = 100))
        assertTrue(table.close(remote, 1, nowMs = 125))
        assertEquals(443, table.lookup(remote, 1, nowMs = 130))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 131))
        // 上限也还是从第一次关闭算起。
        table.record(remote, 2, 443, nowMs = 0)
        assertTrue(table.close(remote, 2, nowMs = 100))
        for (now in longArrayOf(125, 150, 175, 200)) {
            assertEquals(443, table.lookup(remote, 2, nowMs = now, refresh = true))
            assertTrue(table.close(remote, 2, nowMs = now))
        }
        assertEquals(443, table.lookup(remote, 2, nowMs = 220))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 2, nowMs = 221))
    }

    @Test
    fun `关闭 - 没有记录、已经过期、地址的长度不对时返回 false`() {
        val table = NatTable(idleTimeoutMs = 100, closeLingerMs = 30)
        assertFalse(table.close(remote, 1, nowMs = 0))
        assertFalse(table.close(ByteArray(5), 1, nowMs = 0))
        table.record(remote, 1, 443, nowMs = 0)
        assertFalse(table.close(other, 1, nowMs = 0))
        assertFalse(table.close(remote6, 1, nowMs = 0))
        assertFalse(table.close(remote, 2, nowMs = 0))
        assertFalse(table.close(remote, -1, nowMs = 0))
        assertFalse(table.close(remote, 65536, nowMs = 0))
        // 已经过期的关不了，也不会因此又活过来: 没关的按 idleTimeoutMs 算，关闭中的按停留时间算。
        assertFalse(table.close(remote, 1, nowMs = 101))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 101))
        table.record(remote, 2, 443, nowMs = 0)
        assertTrue(table.close(remote, 2, nowMs = 10))
        assertFalse(table.close(remote, 2, nowMs = 41))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 2, nowMs = 41))
        assertEquals(2, table.size)
    }

    @Test
    fun `关闭中的会话 - 同一个键换了远端端口的新连接顶掉它，不算冲突`() {
        for ((address, _) in families) {
            val table = NatTable(idleTimeoutMs = 1000, closeLingerMs = 30)
            assertEquals(Recorded.NEW, table.record(address, 40000, 443, nowMs = 0))
            // 没关的时候是冲突。
            assertEquals(Recorded.CONFLICT, table.record(address, 40000, 80, nowMs = 50))
            assertTrue(table.close(address, 40000, nowMs = 100))
            val syn = outbound(address, 40000, 80, flags = TcpFlags.SYN)
            assertEquals(Recorded.NEW, table.recordOutbound(syn, parsed(syn), nowMs = 110))
            assertEquals(1, table.size)
            assertEquals(80, table.lookup(address, 40000, nowMs = 110))
            // 旧连接晚到的包目的端口对不上，不会被当成新连接的包；新连接的包查得到。
            assertEquals(NatTable.NOT_FOUND, table.outboundPort(address, 40000, 443, nowMs = 111))
            assertEquals(80, table.outboundPort(address, 40000, 80, nowMs = 111))
            // 新的这条不是关闭中的: 过了停留时间、过了上限都还在；再来一个别的端口又是冲突。
            assertEquals(80, table.lookup(address, 40000, nowMs = 142))
            assertEquals(80, table.lookup(address, 40000, nowMs = 221))
            assertEquals(Recorded.CONFLICT, table.record(address, 40000, 8080, nowMs = 221))
            // 它按 idleTimeoutMs 过期（最后活动是 111）。
            assertEquals(80, table.lookup(address, 40000, nowMs = 1111))
            assertEquals(NatTable.NOT_FOUND, table.lookup(address, 40000, nowMs = 1112))
        }
    }

    @Test
    fun `关闭中的会话 - 同一个远端端口再记一次就重新打开`() {
        for ((address, _) in families) {
            val table = NatTable(idleTimeoutMs = 1000, closeLingerMs = 30)
            table.record(address, 40000, 443, nowMs = 0)
            assertTrue(table.close(address, 40000, nowMs = 100))
            val syn = outbound(address, 40000, 443, flags = TcpFlags.SYN)
            assertEquals(Recorded.REFRESHED, table.recordOutbound(syn, parsed(syn), nowMs = 110))
            assertEquals(1, table.size)
            // 不再是关闭中的: 停留时间和上限都不管它了；换一个端口又是冲突。
            assertEquals(443, table.lookup(address, 40000, nowMs = 141))
            assertEquals(443, table.lookup(address, 40000, nowMs = 221))
            assertEquals(Recorded.CONFLICT, table.record(address, 40000, 80, nowMs = 221))
            // 它按 idleTimeoutMs 过期（最后活动是 110）。
            assertEquals(443, table.lookup(address, 40000, nowMs = 1110))
            assertEquals(NatTable.NOT_FOUND, table.lookup(address, 40000, nowMs = 1111))
        }
    }

    @Test
    fun `关闭中的会话 - 重新打开以后再关，停留时间和上限从新的这次关闭算起`() {
        val table = NatTable(idleTimeoutMs = 1000, closeLingerMs = 30)
        table.record(remote, 1, 443, nowMs = 0)
        assertTrue(table.close(remote, 1, nowMs = 100))
        assertEquals(Recorded.REFRESHED, table.record(remote, 1, 443, nowMs = 110))
        assertTrue(table.close(remote, 1, nowMs = 300))
        for (now in longArrayOf(325, 350, 375, 400)) assertEquals(443, table.lookup(remote, 1, nowMs = now, refresh = true))
        assertEquals(443, table.lookup(remote, 1, nowMs = 420))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 421))
    }

    @Test
    fun `关闭中的会话过了停留时间 - 表满时和回收时都算空位`() {
        val table = NatTable(capacity = 2, idleTimeoutMs = 1000, closeLingerMs = 30)
        table.record(remote, 1, 443, nowMs = 0)
        table.record(remote, 2, 443, nowMs = 0)
        assertEquals(Recorded.FULL, table.record(remote, 3, 443, nowMs = 10))
        assertTrue(table.close(remote, 1, nowMs = 10))
        // 停留时间里它还占着位置。
        assertEquals(Recorded.FULL, table.record(remote, 3, 443, nowMs = 40))
        assertEquals(443, table.lookup(remote, 1, nowMs = 40))
        // 过了以后，表满时把它回收，新的记得进去。
        assertEquals(Recorded.NEW, table.record(remote, 3, 443, nowMs = 41))
        assertEquals(2, table.size)
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 41))
        assertEquals(443, table.lookup(remote, 2, nowMs = 41))
        assertEquals(443, table.lookup(remote, 3, nowMs = 41))

        // expire 只回收过了停留时间的。
        assertTrue(table.close(remote, 2, nowMs = 50))
        assertTrue(table.close(remote, 3, nowMs = 60))
        assertEquals(0, table.expire(nowMs = 80))
        assertEquals(1, table.expire(nowMs = 81))
        assertEquals(1, table.size)
        assertEquals(443, table.lookup(remote, 3, nowMs = 81))
        assertEquals(1, table.expire(nowMs = 91))
        assertEquals(0, table.size)
    }

    @Test
    fun `关闭中的会话过了停留时间 - 同一个键再记是新的一条，不是关闭中的`() {
        val table = NatTable(idleTimeoutMs = 1000, closeLingerMs = 30)
        // 同一个远端端口: 过了停留时间以后是新记一条（NEW），不是重新打开（REFRESHED）。
        table.record(remote, 1, 443, nowMs = 0)
        assertTrue(table.close(remote, 1, nowMs = 100))
        assertEquals(Recorded.NEW, table.record(remote, 1, 443, nowMs = 131))
        assertEquals(443, table.lookup(remote, 1, nowMs = 1131))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 1132))
        // 另一个远端端口也一样。
        table.record(remote, 2, 443, nowMs = 0)
        assertTrue(table.close(remote, 2, nowMs = 100))
        assertEquals(Recorded.NEW, table.record(remote, 2, 80, nowMs = 131))
        assertEquals(80, table.lookup(remote, 2, nowMs = 1131))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 2, nowMs = 1132))
        assertEquals(2, table.size)
    }

    @Test
    fun `关闭中的会话 - 删除和清空照旧`() {
        val table = NatTable(closeLingerMs = 30)
        table.record(remote, 1, 443, nowMs = 0)
        assertTrue(table.close(remote, 1, nowMs = 10))
        assertTrue(table.remove(remote, 1))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 10))
        assertFalse(table.close(remote, 1, nowMs = 10))
        // 删掉以后键马上能再用，新的这条不是关闭中的。
        assertEquals(Recorded.NEW, table.record(remote, 1, 80, nowMs = 10))
        assertEquals(80, table.lookup(remote, 1, nowMs = 41))
        assertTrue(table.close(remote, 1, nowMs = 41))
        table.clear()
        assertEquals(0, table.size)
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 41))
    }

    @Test
    fun `按出方向的包关闭 - 目的端口对不上的、不能处理的包不关`() {
        for ((address, _) in families) {
            val table = NatTable(idleTimeoutMs = 1000, closeLingerMs = 30)
            table.record(address, 40000, 443, nowMs = 0)
            // 另一条连接的包（目的端口不一样）、没有记录的流。
            val stray = outbound(address, 40000, 80, flags = TcpFlags.RST)
            assertFalse(table.closeOutbound(stray, parsed(stray), nowMs = 100))
            val unknown = outbound(address, 40001, 443, flags = TcpFlags.RST)
            assertFalse(table.closeOutbound(unknown, parsed(unknown), nowMs = 100))
            // 不完整的包；头不是对这个数组解析的。
            val reset = outbound(address, 40000, 443, flags = TcpFlags.RST)
            assertFalse(table.closeOutbound(reset, PacketHeader().also { it.parse(reset, 0, reset.size - 1) }, nowMs = 100))
            assertFalse(table.closeOutbound(reset.copyOf(20), parsed(reset), nowMs = 100))
            // 上面几次都没有把它关掉: 过了停留时间还在。
            assertEquals(443, table.lookup(address, 40000, nowMs = 131))

            assertTrue(table.closeOutbound(reset, parsed(reset), nowMs = 200))
            assertEquals(443, table.lookup(address, 40000, nowMs = 230))
            assertEquals(NatTable.NOT_FOUND, table.lookup(address, 40000, nowMs = 231))
            // 已经过期的关不了。
            assertFalse(table.closeOutbound(reset, parsed(reset), nowMs = 231))
        }
    }

    @Test
    fun `关闭 - 时间往回走、两个时间离得极远时不会算错`() {
        val table = NatTable(idleTimeoutMs = 1000, closeLingerMs = 30)
        // 关闭时给的时间比最后活动还早: 停留时间从最后活动算起，往回走的时间也不会把它改早。
        table.record(remote, 1, 443, nowMs = 1000)
        assertTrue(table.close(remote, 1, nowMs = 500))
        assertEquals(443, table.lookup(remote, 1, nowMs = 400, refresh = true))
        assertEquals(443, table.lookup(remote, 1, nowMs = 1030))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 1031))
        // 上限也从最后活动算起，不是从那个更早的时间。
        table.record(remote, 2, 443, nowMs = 1000)
        assertTrue(table.close(remote, 2, nowMs = 500))
        for (now in longArrayOf(1025, 1050, 1075, 1100)) assertEquals(443, table.lookup(remote, 2, nowMs = now, refresh = true))
        assertEquals(443, table.lookup(remote, 2, nowMs = 1120))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 2, nowMs = 1121))
        // 减法会溢出的两个时间。
        table.record(remote, 3, 443, nowMs = Long.MIN_VALUE)
        assertTrue(table.close(remote, 3, nowMs = Long.MIN_VALUE))
        assertEquals(443, table.lookup(remote, 3, nowMs = Long.MIN_VALUE + 30))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 3, nowMs = Long.MAX_VALUE))

        // 停留时间大到乘 4 会溢出: 上限封顶在最大值，不会变成负数。
        val half = Long.MAX_VALUE / 2
        val huge = NatTable(closeLingerMs = half)
        assertEquals(Long.MAX_VALUE, huge.closeLingerCapMs)
        huge.record(remote, 1, 443, nowMs = Long.MIN_VALUE)
        assertTrue(huge.close(remote, 1, nowMs = Long.MIN_VALUE))
        assertEquals(443, huge.lookup(remote, 1, nowMs = Long.MIN_VALUE + half, refresh = true))
        assertEquals(443, huge.lookup(remote, 1, nowMs = Long.MIN_VALUE + half + half, refresh = true))
        // 离关闭的时间已经超过能表示的范围（减法溢出）: 过期，尽管离最后活动只有 10 毫秒。
        assertEquals(NatTable.NOT_FOUND, huge.lookup(remote, 1, nowMs = Long.MIN_VALUE + half + half + 10))
    }

    // ---------------------------------------------------------------- 带远端端口的关闭

    @Test
    fun `带远端端口的关闭 - 只在记着的远端端口相同时才关`() {
        for ((address, elsewhere) in families) {
            val table = NatTable(idleTimeoutMs = 1000, closeLingerMs = 30)
            table.record(address, 40000, 443, nowMs = 0)
            // 远端端口对不上、别的源端口、别的地址: 都不关。
            assertFalse(table.close(address, 40000, 80, nowMs = 100))
            assertFalse(table.close(address, 40000, 444, nowMs = 100))
            assertFalse(table.close(address, 40001, 443, nowMs = 100))
            assertFalse(table.close(elsewhere, 40000, 443, nowMs = 100))
            // 地址的长度不对、端口超出范围。
            assertFalse(table.close(ByteArray(5), 40000, 443, nowMs = 100))
            assertFalse(table.close(address, 40000, -1, nowMs = 100))
            assertFalse(table.close(address, 40000, 65536, nowMs = 100))
            assertFalse(table.close(address, -1, 443, nowMs = 100))
            // 上面几次都没有把它关掉: 过了停留时间还在。
            assertEquals(443, table.lookup(address, 40000, nowMs = 131))

            assertTrue(table.close(address, 40000, 443, nowMs = 200))
            assertEquals(443, table.lookup(address, 40000, nowMs = 230))
            assertEquals(NatTable.NOT_FOUND, table.lookup(address, 40000, nowMs = 231))
            // 已经过期的关不了。
            assertFalse(table.close(address, 40000, 443, nowMs = 231))
        }
    }

    @Test
    fun `带远端端口的关闭 - 键被别的连接占了以后，原来那条连接的代理来关，关不到新的头上`() {
        for ((address, _) in families) {
            val table = NatTable(idleTimeoutMs = 100, closeLingerMs = 30)
            // 旧连接: sp 40000 → 443。它过期了（代理那一头还开着，只是很久没有包）。
            table.record(address, 40000, 443, nowMs = 0)
            // 同一个源端口、同一个地址的新连接去的是 80，占了这个键。
            assertEquals(Recorded.NEW, table.record(address, 40000, 80, nowMs = 101))
            // 旧连接的代理这时才来关: 带着它自己的远端端口，关不掉新的这条。
            assertFalse(table.close(address, 40000, 443, nowMs = 110))
            // 新的这条没有变成关闭中: 过了停留时间、过了上限都还在，按 idleTimeoutMs 过期。
            assertEquals(80, table.lookup(address, 40000, nowMs = 141))
            assertEquals(80, table.lookup(address, 40000, nowMs = 201))
            assertEquals(NatTable.NOT_FOUND, table.lookup(address, 40000, nowMs = 202))

            // 对照: 不核对远端端口的那个版本会把新的这条关掉。
            val unchecked = NatTable(idleTimeoutMs = 100, closeLingerMs = 30)
            unchecked.record(address, 40000, 443, nowMs = 0)
            unchecked.record(address, 40000, 80, nowMs = 101)
            assertTrue(unchecked.close(address, 40000, nowMs = 110))
            assertEquals(NatTable.NOT_FOUND, unchecked.lookup(address, 40000, nowMs = 141))
        }
    }

    @Test
    fun `带远端端口的关闭 - 关闭中的会话被新连接顶掉以后，旧连接再关一次不影响新的`() {
        val table = NatTable(idleTimeoutMs = 1000, closeLingerMs = 30)
        table.record(remote, 40000, 443, nowMs = 0)
        assertTrue(table.close(remote, 40000, 443, nowMs = 100))
        assertEquals(Recorded.NEW, table.record(remote, 40000, 80, nowMs = 110))
        assertFalse(table.close(remote, 40000, 443, nowMs = 115))
        assertEquals(80, table.lookup(remote, 40000, nowMs = 300))
        // 新连接自己的代理关得掉。
        assertTrue(table.close(remote, 40000, 80, nowMs = 300))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 40000, nowMs = 331))
    }

    // ---------------------------------------------------------------- 没见过回包的会话

    @Test
    fun `没见过回包的会话 - 过了短的过期时间就过期，正好到时间还不算；见过回包的按 idleTimeoutMs`() {
        for ((address, _) in families) {
            val table = NatTable(idleTimeoutMs = 1000, closeLingerMs = 30, unansweredTimeoutMs = 50)
            val syn = outbound(address, 40000, 443, flags = TcpFlags.SYN)
            assertEquals(Recorded.NEW, table.recordOutbound(syn, parsed(syn), nowMs = 0))
            assertEquals(Recorded.NEW, table.record(address, 40001, 443, nowMs = 0))
            // 40001 见到了回包，40000 没有。
            val reply = inbound(address, 40001)
            assertEquals(443, table.lookupInbound(reply, parsed(reply), nowMs = 10))

            assertEquals(443, table.lookup(address, 40000, nowMs = 50))
            assertEquals(NatTable.NOT_FOUND, table.lookup(address, 40000, nowMs = 51))
            assertEquals(NatTable.NOT_FOUND, table.outboundPort(address, 40000, 443, nowMs = 51))
            val late = inbound(address, 40000)
            assertEquals(NatTable.NOT_FOUND, table.lookupInbound(late, parsed(late), nowMs = 51))
            assertFalse(table.close(address, 40000, 443, nowMs = 51))
            // 过期以后的回包没有让它又活过来。
            assertEquals(NatTable.NOT_FOUND, table.lookup(address, 40000, nowMs = 51))

            assertEquals(443, table.lookup(address, 40001, nowMs = 1010))
            assertEquals(NatTable.NOT_FOUND, table.lookup(address, 40001, nowMs = 1011))
            // 回收和表满时都把它算成空位。
            assertEquals(2, table.size)
            assertEquals(1, table.expire(nowMs = 51))
            assertEquals(1, table.size)
        }
    }

    @Test
    fun `没见过回包的会话 - 重发的开头的包重新计时；出方向别的查询也算活动，但不算回包`() {
        val table = NatTable(idleTimeoutMs = 1000, closeLingerMs = 30, unansweredTimeoutMs = 50)
        // 重发 SYN（再记一次）: 从最后一次算起。
        table.record(remote, 1, 443, nowMs = 0)
        assertEquals(Recorded.REFRESHED, table.record(remote, 1, 443, nowMs = 40))
        assertEquals(443, table.lookup(remote, 1, nowMs = 90))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 91))
        // 出方向的包和代理的查询（带刷新）也只是活动，会话还是"没见过回包"的。
        table.record(remote, 2, 443, nowMs = 0)
        assertEquals(443, table.outboundPort(remote, 2, 443, nowMs = 40))
        assertEquals(443, table.lookup(remote, 2, nowMs = 60, refresh = true))
        assertEquals(443, table.lookup(remote, 2, nowMs = 110))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 2, nowMs = 111))
        // 见过一次回包以后一直算见过: 之后只有出方向的包也按 idleTimeoutMs。
        table.record(remote, 3, 443, nowMs = 0)
        val reply = inbound(remote, 3)
        assertEquals(443, table.lookupInbound(reply, parsed(reply), nowMs = 50))
        assertEquals(Recorded.REFRESHED, table.record(remote, 3, 443, nowMs = 60))
        assertEquals(443, table.lookup(remote, 3, nowMs = 1060))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 3, nowMs = 1061))
    }

    @Test
    fun `没见过回包的会话 - 短的过期时间比 idleTimeoutMs 长时，按 idleTimeoutMs`() {
        val table = NatTable(idleTimeoutMs = 100, unansweredTimeoutMs = 500)
        table.record(remote, 1, 443, nowMs = 0)
        assertEquals(443, table.lookup(remote, 1, nowMs = 100))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 101))
    }

    @Test
    fun `没见过回包的会话 - 关闭以后按关闭的规则算；满了的时候算空位`() {
        val table = NatTable(capacity = 1, idleTimeoutMs = 1000, closeLingerMs = 30, unansweredTimeoutMs = 50)
        table.record(remote, 1, 443, nowMs = 0)
        assertTrue(table.close(remote, 1, 443, nowMs = 45))
        // 关闭中的: 从关闭算起留 30，不是到 50 就没了。
        assertEquals(443, table.lookup(remote, 1, nowMs = 75))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 76))
        // 没见过回包、过了短的过期时间的那条，表满时让给新的连接。
        table.clear()
        table.record(remote, 2, 443, nowMs = 100)
        assertEquals(Recorded.FULL, table.record(remote, 3, 443, nowMs = 150))
        assertEquals(Recorded.NEW, table.record(remote, 3, 443, nowMs = 151))
        assertEquals(1, table.size)
    }

    @Test
    fun `没见过回包的会话 - 顶掉旧的、重新打开的都从没见过算起`() {
        val table = NatTable(idleTimeoutMs = 1000, closeLingerMs = 30, unansweredTimeoutMs = 50)
        // 旧连接见过回包、关了；同一个键换了远端端口的新连接顶掉它: 新的这条还没见过回包。
        table.record(remote, 1, 443, nowMs = 0)
        val reply = inbound(remote, 1)
        assertEquals(443, table.lookupInbound(reply, parsed(reply), nowMs = 1))
        assertTrue(table.close(remote, 1, 443, nowMs = 10))
        assertEquals(Recorded.NEW, table.record(remote, 1, 80, nowMs = 20))
        assertEquals(80, table.lookup(remote, 1, nowMs = 70))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 71))
        // 关闭中的用同一个远端端口重新打开（端口复用）: 也是一条新连接，也还没见过回包。
        table.record(remote, 2, 443, nowMs = 0)
        val second = inbound(remote, 2)
        assertEquals(443, table.lookupInbound(second, parsed(second), nowMs = 1))
        assertTrue(table.close(remote, 2, 443, nowMs = 10))
        assertEquals(Recorded.REFRESHED, table.record(remote, 2, 443, nowMs = 20))
        assertEquals(443, table.lookup(remote, 2, nowMs = 70))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 2, nowMs = 71))
        // 过期以后同一个键再记的也一样。
        table.record(remote, 3, 443, nowMs = 0)
        val third = inbound(remote, 3)
        assertEquals(443, table.lookupInbound(third, parsed(third), nowMs = 1))
        assertEquals(Recorded.NEW, table.record(remote, 3, 443, nowMs = 1002))
        assertEquals(443, table.lookup(remote, 3, nowMs = 1052))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 3, nowMs = 1053))
        // 没关的会话再记一次（重发的 SYN）不会把"见过回包"清掉。
        table.record(remote, 4, 443, nowMs = 0)
        val fourth = inbound(remote, 4)
        assertEquals(443, table.lookupInbound(fourth, parsed(fourth), nowMs = 1))
        assertEquals(Recorded.REFRESHED, table.record(remote, 4, 443, nowMs = 2))
        assertEquals(443, table.lookup(remote, 4, nowMs = 1002))
    }

    @Test
    fun `没见过回包的会话 - 时间往回走、两个时间离得极远时不会算错`() {
        val table = NatTable(idleTimeoutMs = 1000, unansweredTimeoutMs = 50)
        table.record(remote, 1, 443, nowMs = 1000)
        assertEquals(443, table.lookup(remote, 1, nowMs = 500, refresh = true))
        assertEquals(443, table.lookup(remote, 1, nowMs = 1050))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 1, nowMs = 1051))
        table.record(remote, 2, 443, nowMs = Long.MIN_VALUE)
        assertEquals(443, table.lookup(remote, 2, nowMs = Long.MIN_VALUE + 50))
        assertEquals(NatTable.NOT_FOUND, table.lookup(remote, 2, nowMs = Long.MAX_VALUE))
    }

    // ---------------------------------------------------------------- PT-13

    private sealed interface Op {
        data class Record(val flow: Int, val remotePort: Int) : Op
        data class Lookup(val flow: Int, val refresh: Boolean) : Op
        data class LookupOutbound(val flow: Int, val remotePort: Int, val refresh: Boolean) : Op
        data class Close(val flow: Int) : Op

        /** 带远端端口的关闭。 */
        data class CloseExact(val flow: Int, val remotePort: Int) : Op

        /** 代理回给 App 的一个包。 */
        data class Inbound(val flow: Int) : Op
        data class Remove(val flow: Int) : Op
        data class Advance(val ms: Long) : Op
        data object Expire : Op
    }

    /** 一条流的键: 远端地址和源端口。 */
    private class Flow(val address: ByteArray, val sourcePort: Int)

    /**
     * 很小的一组流，故意挑容易混的: 同一个源端口配不同的地址，同一个地址配不同的源端口，
     * IPv4 地址和后 4 个字节相同的 IPv6 地址。
     */
    private val flows: List<Flow> = run {
        val v4 = ip("198.51.100.1").toByteArray()
        val addresses = listOf(v4, ByteArray(12) + v4, ip("192.0.2.10").toByteArray(), ip("2001:db8::10").toByteArray(), ip("2001:db8:0:1::10").toByteArray())
        addresses.flatMap { address -> listOf(1000, 1001, 65535).map { Flow(address, it) } }
    }

    private val remotePorts: Arb<Int> = Arb.element(0, 80, 443, 65535)

    private val ops: Arb<List<Op>> = Arb.list(
        arbitrary {
            val flow = Arb.int(flows.indices).bind()
            when (Arb.int(0..17).bind()) {
                0, 1, 2, 3 -> Op.Record(flow, remotePorts.bind())
                4, 5 -> Op.Lookup(flow, Arb.boolean().bind())
                6, 7 -> Op.LookupOutbound(flow, remotePorts.bind(), Arb.boolean().bind())
                8 -> Op.Close(flow)
                9, 10 -> Op.CloseExact(flow, remotePorts.bind())
                11, 12 -> Op.Inbound(flow)
                13 -> Op.Remove(flow)
                // 有长有短: 长的越过过期时间，短的落在停留时间、"没见过回包"的过期时间里面和它们的两边。
                14, 15, 16 -> Op.Advance(Arb.choice(Arb.long(0L..150L), Arb.long(0L..35L)).bind())
                else -> Op.Expire
            }
        },
        0..80,
    )

    /**
     * 一条连接收尾的样子: 记下以后马上关闭，然后密密地来包（多数会刷新活动时间），时间一小步一小步地走。
     * 上面那种随便排的序列很少能让一条关闭中的会话一直有活动、一路走到上限，这种专门走到那里。
     */
    private val tails: Arb<List<Op>> = Arb.list(
        arbitrary {
            when (Arb.int(0..9).bind()) {
                0, 1, 2 -> Op.Lookup(0, refresh = true)
                3 -> Op.Inbound(0)
                4 -> Op.LookupOutbound(0, 443, refresh = true)
                5 -> Op.Lookup(0, refresh = false)
                6 -> if (Arb.boolean().bind()) Op.Close(0) else Op.CloseExact(0, 443)
                else -> Op.Advance(Arb.long(0L..20L).bind())
            }
        },
        0..80,
    ).map { listOf(Op.Record(0, 443), Op.Close(0)) + it }

    /**
     * 一条一直没人应的连接: 记下以后只有重发的开头的包和出方向的查询，时间一小步一小步地走，偶尔才来一个回包。
     * 专门走到"没见过回包"的过期时间的两边。
     */
    private val unanswered: Arb<List<Op>> = Arb.list(
        arbitrary {
            when (Arb.int(0..11).bind()) {
                0, 1 -> Op.Record(0, 443)
                2 -> Op.LookupOutbound(0, 443, refresh = true)
                3, 4 -> Op.Lookup(0, refresh = false)
                5 -> Op.Inbound(0)
                6 -> Op.CloseExact(0, Arb.element(80, 443).bind())
                else -> Op.Advance(Arb.long(0L..25L).bind())
            }
        },
        0..60,
    ).map { listOf(Op.Record(0, 443)) + it }

    /** 三种序列: 随便排的占一半，另外两种各占四分之一。 */
    private val sequences: Arb<List<Op>> = Arb.choice(ops, ops, tails, unanswered)

    /** 对照用的表: 同样的规则，用最直白的写法（过期按"到哪个时刻为止"算，不按"过了多久"算）。 */
    private class Model(val capacity: Int, val timeout: Long, val linger: Long, val unanswered: Long) {
        /** [closedAt] 不是 null 表示关闭中，值是第一次关闭的时间。[answered]: 见过回包没有。 */
        class Entry(val remotePort: Int, var lastActive: Long, var closedAt: Long? = null, var answered: Boolean = false)

        val entries = HashMap<Int, Entry>()

        fun alive(entry: Entry, now: Long): Boolean {
            val closedAt = entry.closedAt
                ?: return now <= entry.lastActive + if (entry.answered) timeout else minOf(timeout, unanswered)
            return now <= minOf(maxOf(closedAt, entry.lastActive) + linger, closedAt + 4 * linger)
        }

        fun record(flow: Int, remotePort: Int, now: Long): Recorded {
            val entry = entries[flow]
            if (entry != null && alive(entry, now)) {
                if (entry.remotePort == remotePort) {
                    entry.lastActive = now
                    // 重新打开的是一条新连接: 还没见过回包。
                    if (entry.closedAt != null) entry.answered = false
                    entry.closedAt = null
                    return Recorded.REFRESHED
                }
                if (entry.closedAt == null) return Recorded.CONFLICT
            }
            if (entry == null && entries.size >= capacity) {
                entries.values.removeAll { !alive(it, now) }
                if (entries.size >= capacity) return Recorded.FULL
            }
            entries[flow] = Entry(remotePort, now)
            return Recorded.NEW
        }

        /** [remotePort] 不是 null 时是按出方向的包查: 记着的端口和它不一样就查不到。[inbound]: 这是一个回包。 */
        fun lookup(flow: Int, now: Long, refresh: Boolean, remotePort: Int? = null, inbound: Boolean = false): Int {
            val entry = entries[flow]?.takeIf { alive(it, now) } ?: return NatTable.NOT_FOUND
            if (remotePort != null && entry.remotePort != remotePort) return NatTable.NOT_FOUND
            if (refresh) entry.lastActive = now
            if (inbound) entry.answered = true
            return entry.remotePort
        }

        /** [remotePort] 不是 null 时是带远端端口的关闭: 记着的端口和它不一样就不关。 */
        fun close(flow: Int, now: Long, remotePort: Int? = null): Boolean {
            val entry = entries[flow]?.takeIf { alive(it, now) } ?: return false
            if (remotePort != null && entry.remotePort != remotePort) return false
            if (entry.closedAt == null) entry.closedAt = now
            return true
        }
    }

    @Test
    fun `PT-13 任意的增、查、关闭、过期序列下，不同的流不会查到对方的目的地址`() {
        PropTest.forAll(sequences, Arb.int(1..6)) { sequence, capacity ->
            val table = NatTable(capacity = capacity, idleTimeoutMs = 100, closeLingerMs = 30, unansweredTimeoutMs = 45)
            val model = Model(capacity, timeout = 100, linger = 30, unanswered = 45)
            // 每条流最近一次记成功的远端端口。查到的只能是它。
            val recorded = HashMap<Int, Int>()
            var now = 0L
            for (op in sequence) {
                when (op) {
                    is Op.Record -> {
                        val flow = flows[op.flow]
                        val result = table.record(flow.address, flow.sourcePort, op.remotePort, now)
                        assertEquals(model.record(op.flow, op.remotePort, now), result, "$op")
                        if (result == Recorded.NEW || result == Recorded.REFRESHED) recorded[op.flow] = op.remotePort
                    }
                    is Op.Lookup -> {
                        val flow = flows[op.flow]
                        val found = table.lookup(flow.address, flow.sourcePort, now, op.refresh)
                        if (found != NatTable.NOT_FOUND) assertEquals(recorded[op.flow], found, "查到了别的流的端口: $op")
                        assertEquals(model.lookup(op.flow, now, op.refresh), found, "$op")
                    }
                    is Op.LookupOutbound -> {
                        val flow = flows[op.flow]
                        val packet = outbound(flow.address, flow.sourcePort, op.remotePort)
                        val found = table.lookupOutbound(packet, parsed(packet), now, op.refresh)
                        if (found != NatTable.NOT_FOUND) assertEquals(op.remotePort, found, "查到的不是这个包要去的端口: $op")
                        assertEquals(model.lookup(op.flow, now, op.refresh, op.remotePort), found, "$op")
                    }
                    is Op.Close -> {
                        val flow = flows[op.flow]
                        assertEquals(model.close(op.flow, now), table.close(flow.address, flow.sourcePort, now), "$op")
                    }
                    is Op.CloseExact -> {
                        val flow = flows[op.flow]
                        val closed = table.close(flow.address, flow.sourcePort, op.remotePort, now)
                        if (closed) assertEquals(recorded[op.flow], op.remotePort, "关掉了记着别的端口的会话: $op")
                        assertEquals(model.close(op.flow, now, op.remotePort), closed, "$op")
                    }
                    is Op.Inbound -> {
                        val flow = flows[op.flow]
                        val packet = inbound(flow.address, flow.sourcePort)
                        val found = table.lookupInbound(packet, parsed(packet), now)
                        if (found != NatTable.NOT_FOUND) assertEquals(recorded[op.flow], found, "查到了别的流的端口: $op")
                        assertEquals(model.lookup(op.flow, now, refresh = true, inbound = true), found, "$op")
                    }
                    is Op.Remove -> {
                        val flow = flows[op.flow]
                        assertEquals(model.entries.remove(op.flow) != null, table.remove(flow.address, flow.sourcePort), "$op")
                    }
                    is Op.Advance -> now += op.ms
                    Op.Expire -> {
                        val before = model.entries.size
                        model.entries.values.removeAll { !model.alive(it, now) }
                        assertEquals(before - model.entries.size, table.expire(now))
                    }
                }
                assertEquals(model.entries.size, table.size)
                assertTrue(table.size <= capacity)
            }
            // 最后把每条流都查一遍。
            for ((index, flow) in flows.withIndex()) {
                val found = table.lookup(flow.address, flow.sourcePort, now)
                assertEquals(model.lookup(index, now, refresh = false), found)
                if (found != NatTable.NOT_FOUND) assertEquals(recorded[index], found)
            }
        }
    }

    /** 测试自己记的一条流: 最近一次记成功的端口、最后一次活动的时间、第一次关闭的时间（没关是 null）、见过回包没有。 */
    private class Seen(val remotePort: Int, var touched: Long, var closedAt: Long? = null, var answered: Boolean = false)

    @Test
    fun `PT-13 任意的增、查、关闭、过期序列下，表里不超过容量，过了期限的会话查不到`() {
        val idle = 100L
        val linger = 30L
        val unansweredFor = 45L
        PropTest.forAll(sequences, Arb.int(1..6)) { sequence, capacity ->
            val table = NatTable(capacity = capacity, idleTimeoutMs = idle, closeLingerMs = linger, unansweredTimeoutMs = unansweredFor)
            val seen = HashMap<Int, Seen>()
            var now = 0L

            // 查到了一条: 它必须是记过的那条，并且还没过期限。期限只用上面四个数算，不看表里面。
            fun verify(flow: Int, found: Int, refreshed: Boolean, op: Any, inbound: Boolean = false) {
                if (found == NatTable.NOT_FOUND) return
                val entry = seen[flow] ?: error("没记过（或者删掉了）的流查到了 $found: $op")
                assertEquals(entry.remotePort, found, "$op")
                val closedAt = entry.closedAt
                if (closedAt == null) {
                    assertTrue(now <= entry.touched + idle, "过期了还查得到: $op，时间 $now，最后活动 ${entry.touched}")
                    if (!entry.answered) {
                        assertTrue(now <= entry.touched + unansweredFor, "没见过回包的会话过期了还查得到: $op，时间 $now，最后活动 ${entry.touched}")
                    }
                } else {
                    assertTrue(now <= maxOf(closedAt, entry.touched) + linger, "过了停留时间还查得到: $op，时间 $now，关闭 $closedAt，最后活动 ${entry.touched}")
                    assertTrue(now <= closedAt + NatTable.CLOSE_LINGER_CAP_FACTOR * linger, "过了上限还查得到: $op，时间 $now，关闭 $closedAt")
                }
                if (refreshed) entry.touched = now
                if (inbound) entry.answered = true
            }

            for (op in sequence) {
                when (op) {
                    is Op.Record -> {
                        val flow = flows[op.flow]
                        val result = table.record(flow.address, flow.sourcePort, op.remotePort, now)
                        // 记成功的（新的、顶掉的、重新打开的、刷新的）都是一条没关的会话，活动时间是现在。
                        // 只有"没关的会话又记了一次"留着原来见过回包的记号，别的都是一条新连接。
                        if (result == Recorded.NEW || result == Recorded.REFRESHED) {
                            val before = seen[op.flow]
                            val kept = result == Recorded.REFRESHED && before != null && before.closedAt == null && before.answered
                            seen[op.flow] = Seen(op.remotePort, now, answered = kept)
                        }
                    }
                    is Op.Lookup -> {
                        val flow = flows[op.flow]
                        verify(op.flow, table.lookup(flow.address, flow.sourcePort, now, op.refresh), op.refresh, op)
                    }
                    is Op.LookupOutbound -> {
                        val flow = flows[op.flow]
                        val packet = outbound(flow.address, flow.sourcePort, op.remotePort)
                        val found = table.lookupOutbound(packet, parsed(packet), now, op.refresh)
                        if (found != NatTable.NOT_FOUND) assertEquals(op.remotePort, found, "$op")
                        verify(op.flow, found, op.refresh, op)
                    }
                    is Op.Close -> {
                        val flow = flows[op.flow]
                        if (table.close(flow.address, flow.sourcePort, now)) {
                            val entry = seen[op.flow] ?: error("没记过（或者删掉了）的流关得掉: $op")
                            if (entry.closedAt == null) entry.closedAt = now
                        }
                    }
                    is Op.CloseExact -> {
                        val flow = flows[op.flow]
                        if (table.close(flow.address, flow.sourcePort, op.remotePort, now)) {
                            val entry = seen[op.flow] ?: error("没记过（或者删掉了）的流关得掉: $op")
                            assertEquals(entry.remotePort, op.remotePort, "关掉了记着别的端口的会话: $op")
                            if (entry.closedAt == null) entry.closedAt = now
                        }
                    }
                    is Op.Inbound -> {
                        val flow = flows[op.flow]
                        val packet = inbound(flow.address, flow.sourcePort)
                        verify(op.flow, table.lookupInbound(packet, parsed(packet), now), refreshed = true, op = op, inbound = true)
                    }
                    is Op.Remove -> {
                        val flow = flows[op.flow]
                        table.remove(flow.address, flow.sourcePort)
                        seen.remove(op.flow)
                    }
                    is Op.Advance -> now += op.ms
                    Op.Expire -> table.expire(now)
                }
                assertTrue(table.size <= capacity, "表里有 ${table.size} 条，容量是 $capacity")
            }
            // 最后把每条流都查一遍，再回收: 剩下的每一条都还查得到。
            var alive = 0
            for ((index, flow) in flows.withIndex()) {
                val found = table.lookup(flow.address, flow.sourcePort, now)
                verify(index, found, refreshed = false, op = "最后查流 $index")
                if (found != NatTable.NOT_FOUND) alive++
            }
            table.expire(now)
            assertEquals(alive, table.size)
        }
    }

    @Test
    fun `PT-13 两个线程同时用 - 查到的永远是这条流自己的端口`() {
        // 每条流只会记一个固定的端口（由流的序号定），所以不管两个线程怎么交错，查到的只能是它或者查不到。
        val table = NatTable(capacity = 8, idleTimeoutMs = 50, closeLingerMs = 10, unansweredTimeoutMs = 20)
        val failure = AtomicReference<Throwable?>(null)
        fun portOf(flow: Int): Int = 10_000 + flow

        fun worker(seed: Int): Thread = Thread {
            try {
                var state = seed
                for (step in 0 until 20_000) {
                    state = state * 1_103_515_245 + 12_345
                    val index = (state ushr 8) % flows.size
                    val flow = flows[index]
                    val now = step.toLong()
                    when ((state ushr 4) % 8) {
                        0, 1 -> table.record(flow.address, flow.sourcePort, portOf(index), now)
                        2 -> table.remove(flow.address, flow.sourcePort)
                        3 -> table.expire(now)
                        4 -> table.close(flow.address, flow.sourcePort, now)
                        5 -> table.close(flow.address, flow.sourcePort, portOf(index), now)
                        6 -> {
                            val packet = inbound(flow.address, flow.sourcePort)
                            val port = table.lookupInbound(packet, PacketHeader().also { it.parse(packet, 0, packet.size) }, now)
                            check(port == NatTable.NOT_FOUND || port == portOf(index)) { "流 $index 的回包查到了 $port" }
                        }
                        else -> Unit
                    }
                    val found = table.lookup(flow.address, flow.sourcePort, now, refresh = step % 2 == 0)
                    check(found == NatTable.NOT_FOUND || found == portOf(index)) { "流 $index 查到了 $found" }
                    check(table.size <= 8)
                }
            } catch (error: Throwable) {
                failure.compareAndSet(null, error)
            }
        }

        val threads = listOf(worker(1), worker(2), worker(3))
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertNull(failure.get())
    }

    private companion object {
        /** 本机代理的端口，随便定的一个。 */
        const val PROXY_PORT = 8123
    }
}
