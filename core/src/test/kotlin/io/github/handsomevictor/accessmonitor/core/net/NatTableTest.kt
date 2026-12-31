package io.github.handsomevictor.accessmonitor.core.net

import io.github.handsomevictor.accessmonitor.core.net.NatTable.Recorded
import io.github.handsomevictor.accessmonitor.core.net.NetSamples.ip
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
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
    fun `容量和过期时间必须大于 0`() {
        assertThrows(IllegalArgumentException::class.java) { NatTable(capacity = 0) }
        assertThrows(IllegalArgumentException::class.java) { NatTable(idleTimeoutMs = 0) }
        assertEquals(NatTable.DEFAULT_CAPACITY, NatTable().capacity)
        assertEquals(NatTable.DEFAULT_IDLE_TIMEOUT_MS, NatTable().idleTimeoutMs)
    }

    // ---------------------------------------------------------------- PT-13

    private sealed interface Op {
        data class Record(val flow: Int, val remotePort: Int) : Op
        data class Lookup(val flow: Int, val refresh: Boolean) : Op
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

    private val ops: Arb<List<Op>> = Arb.list(
        arbitrary {
            val flow = Arb.int(flows.indices).bind()
            when (Arb.int(0..9).bind()) {
                0, 1, 2, 3 -> Op.Record(flow, Arb.element(0, 80, 443, 65535).bind())
                4, 5, 6 -> Op.Lookup(flow, Arb.boolean().bind())
                7 -> Op.Remove(flow)
                8 -> Op.Advance(Arb.long(0L..150L).bind())
                else -> Op.Expire
            }
        },
        0..80,
    )

    /** 对照用的表: 同样的规则，用最直白的写法。 */
    private class Model(val capacity: Int, val timeout: Long) {
        class Entry(val remotePort: Int, var lastActive: Long)

        val entries = HashMap<Int, Entry>()

        fun alive(entry: Entry, now: Long): Boolean = now - entry.lastActive <= timeout

        fun record(flow: Int, remotePort: Int, now: Long): Recorded {
            val entry = entries[flow]
            if (entry != null && alive(entry, now)) {
                if (entry.remotePort != remotePort) return Recorded.CONFLICT
                entry.lastActive = now
                return Recorded.REFRESHED
            }
            if (entry == null && entries.size >= capacity) {
                entries.values.removeAll { !alive(it, now) }
                if (entries.size >= capacity) return Recorded.FULL
            }
            entries[flow] = Entry(remotePort, now)
            return Recorded.NEW
        }

        fun lookup(flow: Int, now: Long, refresh: Boolean): Int {
            val entry = entries[flow]?.takeIf { alive(it, now) } ?: return NatTable.NOT_FOUND
            if (refresh) entry.lastActive = now
            return entry.remotePort
        }
    }

    @Test
    fun `PT-13 任意的增、查、过期序列下，不同的流不会查到对方的目的地址`() {
        PropTest.forAll(ops, Arb.int(1..6)) { sequence, capacity ->
            val table = NatTable(capacity = capacity, idleTimeoutMs = 100)
            val model = Model(capacity, timeout = 100)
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

    @Test
    fun `PT-13 两个线程同时用 - 查到的永远是这条流自己的端口`() {
        // 每条流只会记一个固定的端口（由流的序号定），所以不管两个线程怎么交错，查到的只能是它或者查不到。
        val table = NatTable(capacity = 8, idleTimeoutMs = 50)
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
                    when ((state ushr 4) % 5) {
                        0, 1 -> table.record(flow.address, flow.sourcePort, portOf(index), now)
                        2 -> table.remove(flow.address, flow.sourcePort)
                        3 -> table.expire(now)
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
}
