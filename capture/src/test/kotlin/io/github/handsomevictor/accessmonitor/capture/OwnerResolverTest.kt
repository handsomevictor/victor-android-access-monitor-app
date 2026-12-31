package io.github.handsomevictor.accessmonitor.capture

import io.github.handsomevictor.accessmonitor.core.net.FlowProtocol
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 查归属: UID 到包名，共用 UID、查不到、出错、排不上队的情况。 */
class OwnerResolverTest {

    private val tunV4 = byteArrayOf(10, 0, 0, 2)
    private val tunV6 = ByteArray(16).also { it[0] = 0xfd.toByte(); it[15] = 1 }
    private val address = byteArrayOf(192.toByte(), 0, 2, 10)
    private val address6 = ByteArray(16).also { it[0] = 0x20; it[1] = 0x01; it[2] = 0x0d; it[3] = 0xb8.toByte(); it[15] = 9 }
    private var resolver: OwnerResolver? = null

    @After
    fun tearDown() {
        resolver?.close()
    }

    private fun recorder(lookup: OwnerLookup, packagesOf: (Int) -> List<String>, tunV6: ByteArray? = this.tunV6): FlowRecorder {
        resolver?.close()
        val created = OwnerResolver(lookup, packagesOf).also { resolver = it }
        return FlowRecorder({ 0 }, { 0 }, DnsCache(), tunV4, tunV6, created)
    }

    /** 登记一条流，等它的归属查完。 */
    private fun FlowRecorder.owned(protocol: FlowProtocol = FlowProtocol.TCP, to: ByteArray = address): Owner {
        val flow = opened(protocol, to, 40000, 443)
        await("归属查完") { flow.owner != null }
        return flow.owner!!
    }

    @Test
    fun `一个 UID 下面只有一个应用 - 包名就是它`() {
        assertEquals(Owner(10123, "com.example.one"), recorder({ _, _, _ -> 10123 }, { listOf("com.example.one") }).owned())
    }

    @Test
    fun `问系统时用的是改写之前的地址 - 本机一头是网卡的地址和源端口，远端是要连的地址和端口`() {
        val asked = CopyOnWriteArrayList<Triple<Int, InetSocketAddress, InetSocketAddress>>()
        val recorder = recorder({ protocol, from, to -> asked += Triple(protocol, from, to); 10123 }, { listOf("com.example.one") })
        recorder.owned(FlowProtocol.TCP)
        recorder.owned(FlowProtocol.UDP, address6)
        assertEquals(
            listOf(
                Triple(6, InetSocketAddress(InetAddress.getByAddress(tunV4), 40000), InetSocketAddress(InetAddress.getByAddress(address), 443)),
                Triple(17, InetSocketAddress(InetAddress.getByAddress(tunV6), 40000), InetSocketAddress(InetAddress.getByAddress(address6), 443)),
            ),
            asked.toList(),
        )
    }

    @Test
    fun `网卡上没有配 IPv6 时来的 IPv6 流 - 不问系统，归属不知道`() {
        val recorder = recorder({ _, _, _ -> error("不该问") }, { emptyList() }, tunV6 = null)
        assertEquals(Owner.UNKNOWN, recorder.owned(to = address6))
    }

    @Test
    fun `几个应用共用一个 UID - UID 照记，包名记成不知道`() {
        assertEquals(Owner(1000, null), recorder({ _, _, _ -> 1000 }, { listOf("com.example.a", "com.example.b") }).owned())
    }

    @Test
    fun `UID 下面一个应用都没有 - 包名不知道`() {
        assertEquals(Owner(0, null), recorder({ _, _, _ -> 0 }, { emptyList() }).owned())
    }

    @Test
    fun `系统说查不到、或者拒绝回答 - 归属不知道，不崩`() {
        assertEquals(Owner.UNKNOWN, recorder({ _, _, _ -> -1 }, { error("查不到 UID 时不该问包名") }).owned())
        assertEquals(Owner.UNKNOWN, recorder({ _, _, _ -> throw SecurityException("no") }, { emptyList() }).owned())
        // 问包名的时候出错: UID 照记。
        assertEquals(Owner(10005, null), recorder({ _, _, _ -> 10005 }, { throw IllegalStateException("gone") }).owned())
    }

    @Test
    fun `同一个 UID 的包名只问一次，共用的也只问一次`() {
        val asked = AtomicInteger()
        val recorder = recorder({ _, _, to -> if (to.port == 443) 10123 else 1000 }, { uid ->
            asked.incrementAndGet()
            if (uid == 10123) listOf("com.example.one") else listOf("a", "b")
        })
        repeat(3) { assertEquals(Owner(10123, "com.example.one"), recorder.owned()) }
        assertEquals(1, asked.get())
    }

    @Test
    fun `查询在自己的线程上做，不占调用的线程`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var thread = ""
        val recorder = recorder(
            { _, _, _ ->
                thread = Thread.currentThread().name
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                10123
            },
            { listOf("com.example.one") },
        )
        // 系统还没回答的时候，登记已经返回了，流的归属还是"没查到"。
        val flow = recorder.opened(FlowProtocol.TCP, address, 40000, 443)
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        assertNull(flow.owner)
        assertEquals(OwnerResolver.THREAD_NAME, thread)
        release.countDown()
        await("归属查完") { flow.owner != null }
        assertEquals(Owner(10123, "com.example.one"), flow.owner)
    }

    @Test
    fun `队列满了、已经停了 - 那些流的归属马上记成不知道`() {
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val created = OwnerResolver(
            { _, _, _ ->
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                10123
            },
            { listOf("com.example.one") },
            queueCapacity = 1,
        ).also { resolver = it }
        val recorder = FlowRecorder({ 0 }, { 0 }, DnsCache(), tunV4, null, created)
        val first = recorder.opened(FlowProtocol.TCP, address, 1, 443)
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val queued = recorder.opened(FlowProtocol.TCP, address, 2, 443)
        val overflow = recorder.opened(FlowProtocol.TCP, address, 3, 443)
        // 第一条正在查，第二条排着，第三条排不上: 只有第三条马上有结论。
        assertNull(first.owner)
        assertNull(queued.owner)
        assertEquals(Owner.UNKNOWN, overflow.owner)
        release.countDown()
        await("排着的那条查完") { queued.owner != null }
        created.close()
        assertEquals(Owner.UNKNOWN, recorder.opened(FlowProtocol.TCP, address, 4, 443).owner)
    }
}
