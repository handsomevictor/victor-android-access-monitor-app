package io.github.handsomevictor.accessmonitor.capture

import io.github.handsomevictor.accessmonitor.core.net.CaptureScope
import io.github.handsomevictor.accessmonitor.core.net.FlowMerge
import io.github.handsomevictor.accessmonitor.core.net.FlowProtocol
import io.github.handsomevictor.accessmonitor.core.net.MergedFlow
import io.github.handsomevictor.accessmonitor.core.net.Sniffed
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** 把记录写进存储，和会话的开始、结束、给上一次收尾。 */
class FlowWriterTest {

    /** 记在内存里的存储。 */
    private class FakeStore : CaptureStore {
        val log = CopyOnWriteArrayList<String>()
        val batches = CopyOnWriteArrayList<List<MergedFlow>>()

        @Volatile
        var nextId = 7L

        @Volatile
        var sessionGone = false

        @Volatile
        var failWrites = false

        /** 不是 null 时，每次写都先等它。 */
        @Volatile
        var gate: CompletableDeferred<Unit>? = null

        val writing = CompletableDeferred<Unit>()

        override suspend fun start(scope: CaptureScope): Long {
            log += "start ${CaptureScope.encode(scope)}"
            return nextId++
        }

        override suspend fun recordRows(sessionId: Long, rows: Collection<MergedFlow>): Boolean {
            writing.complete(Unit)
            gate?.await()
            if (failWrites) throw IOException("disk full")
            if (sessionGone) return false
            log += "rows $sessionId ${rows.size}"
            batches += rows.toList()
            return true
        }

        override suspend fun end(sessionId: Long): Boolean {
            log += "end $sessionId"
            return true
        }

        override suspend fun discard(sessionId: Long): Boolean {
            log += "discard $sessionId"
            return true
        }

        override suspend fun closeUnfinished(): Int {
            log += "closeUnfinished"
            return 2
        }
    }

    private val store = FakeStore()
    private val sessions = CaptureSessions(store)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val failures = CopyOnWriteArrayList<StopReason>()
    private val written = CopyOnWriteArrayList<Long>()

    @Volatile
    private var wallNow = 1_000L
    private val recorder = FlowRecorder({ wallNow }, { 0 }, DnsCache(), byteArrayOf(10, 0, 0, 2), null, { _, _, _, _ -> })
    private val remote = byteArrayOf(192.toByte(), 0, 2, 10)

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun writer(sessionId: Long = 7) = FlowWriter(recorder, sessions, sessionId, scope, onWritten = { written += it }) { failures += it }

    /** 一条已经定下来的流。 */
    private fun flow(port: Int = 443): LiveFlow = recorder.opened(FlowProtocol.TCP, remote, 40000, port).apply {
        ownerFound(Owner(10123, "com.example.app"))
        sniffed(Sniffed.NotMatched)
    }

    private fun <T> wait(block: suspend () -> T): T = runBlocking { withTimeout(10_000) { block() } }

    @Test
    fun `该写的时候写一批；结束时把剩下的写完；合起来一个字节不多不少`() {
        val writer = writer()
        val flow = flow()
        flow.addUp(100)
        writer.request()
        await("第一批写进去") { store.batches.size == 1 }
        assertEquals(100L, store.batches[0].single().bytesUp)

        flow.addUp(11)
        flow.addDown(2_000)
        flow.close()
        // 还有一条到最后都没定下来的。
        recorder.opened(FlowProtocol.UDP, remote, 40001, 53).addUp(40)
        wait { writer.finish() }

        val total = FlowMerge.mergeRows(store.batches.flatten())
        assertEquals(2, total.size)
        val tcp = total.first { it.protocol == FlowProtocol.TCP }
        assertEquals(111L, tcp.bytesUp)
        assertEquals(2_000L, tcp.bytesDown)
        assertEquals(1L, tcp.count)
        assertEquals(40L, total.first { it.protocol == FlowProtocol.UDP }.bytesUp)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `没有新东西 - 不写`() {
        val writer = writer()
        writer.request()
        wait { writer.finish() }
        assertTrue(store.batches.isEmpty())
        assertTrue(store.log.isEmpty())
    }

    @Test
    fun `写的时候又来的请求合成一次；结束时等正在写的那一批写完`() {
        val gate = CompletableDeferred<Unit>()
        store.gate = gate
        val writer = writer()
        val flow = flow()
        flow.addUp(1)
        writer.request()
        wait { store.writing.await() }
        // 第一批卡在存储里。这期间又来了三次请求和一些字节。
        repeat(3) {
            flow.addUp(10)
            writer.request()
        }
        var finished = false
        val finishing = scope.launch {
            writer.finish()
            finished = true
        }
        Thread.sleep(100)
        assertFalse("正在写的那一批还没写完，结束不能先返回", finished)
        gate.complete(Unit)
        wait { finishing.join() }
        // 一共两批: 卡住的那一批，和之后合在一起的一批。
        assertEquals(listOf(1L, 30L), store.batches.map { it.single().bytesUp })
    }

    @Test
    fun `这次会话不在了 - 报告记录被删，之后不再写`() {
        store.sessionGone = true
        val writer = writer()
        val flow = flow()
        flow.addUp(1)
        writer.request()
        await("报告") { failures.size == 1 }
        assertEquals(listOf(StopReason.RECORD_DELETED), failures.toList())
        store.sessionGone = false
        flow.addUp(1)
        wait { writer.finish() }
        assertTrue(store.batches.isEmpty())
        assertEquals(1, failures.size)
    }

    @Test
    fun `存储出错 - 报告存储出错，之后不再写，结束照常返回`() {
        store.failWrites = true
        val writer = writer()
        val flow = flow()
        flow.addUp(1)
        writer.request()
        await("报告") { failures.size == 1 }
        assertEquals(listOf(StopReason.STORAGE_ERROR), failures.toList())
        flow.addUp(1)
        wait { writer.finish() }
        assertEquals(1, failures.size)
    }

    // ---------------------------------------------------------------- 马上写（界面上的"刷新"）

    @Test
    fun `马上写 - 返回的时候这一批已经在存储里了`() {
        val writer = writer()
        val flow = flow()
        flow.addUp(100)
        wait { writer.writeNow() }
        assertEquals(listOf(100L), store.batches.map { it.single().bytesUp })

        flow.addUp(5)
        wait { writer.writeNow() }
        assertEquals(listOf(100L, 5L), store.batches.map { it.single().bytesUp })
        wait { writer.finish() }
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `马上写 - 没有新东西可写时也正常返回，不写`() {
        val writer = writer()
        wait { writer.writeNow() }
        wait { writer.writeNow() }
        assertTrue(store.batches.isEmpty())
        assertTrue(written.isEmpty())
        wait { writer.finish() }
    }

    @Test
    fun `马上写 - 前一批正在写的时候来的，要等到之后的那一批写完才返回`() {
        val gate = CompletableDeferred<Unit>()
        store.gate = gate
        val writer = writer()
        val flow = flow()
        flow.addUp(1)
        writer.request()
        wait { store.writing.await() }
        // 第一批卡在存储里。这时又有了新的字节，然后有人点了刷新。
        flow.addUp(20)
        var returned = false
        val refreshing = scope.launch {
            writer.writeNow()
            returned = true
        }
        Thread.sleep(100)
        assertFalse("新的字节还没写进去，不能先返回", returned)
        gate.complete(Unit)
        wait { refreshing.join() }
        assertEquals(listOf(1L, 20L), store.batches.map { it.single().bytesUp })
        wait { writer.finish() }
    }

    @Test
    fun `马上写 - 几处同时来，都返回，字节一个不多不少`() {
        val writer = writer()
        val flow = flow()
        flow.addUp(7)
        val all = List(8) { scope.launch { writer.writeNow() } }
        wait { all.forEach { it.join() } }
        wait { writer.finish() }
        assertEquals(7L, FlowMerge.mergeRows(store.batches.flatten()).single().bytesUp)
    }

    @Test
    fun `马上写 - 抓包已经结束、或者正在结束时来的，不会一直等`() {
        val writer = writer()
        flow().addUp(3)
        wait { writer.finish() }
        wait { writer.writeNow() }
        assertEquals(1, store.batches.size)

        // 结束的那一批卡在存储里的时候来的: 等它写完就返回。
        val gate = CompletableDeferred<Unit>()
        val slow = FakeStore().apply { this.gate = gate }
        val other = FlowWriter(recorder, CaptureSessions(slow), 7, scope) { failures += it }
        flow(port = 8443).addUp(9)
        val finishing = scope.launch { other.finish() }
        wait { slow.writing.await() }
        val refreshing = scope.launch { other.writeNow() }
        gate.complete(Unit)
        wait {
            finishing.join()
            refreshing.join()
        }
        assertEquals(1, slow.batches.size)
    }

    @Test
    fun `马上写 - 存储出错以后也正常返回`() {
        store.failWrites = true
        val writer = writer()
        val flow = flow()
        flow.addUp(1)
        wait { writer.writeNow() }
        assertEquals(listOf(StopReason.STORAGE_ERROR), failures.toList())
        flow.addUp(1)
        wait { writer.writeNow() }
        assertEquals(1, failures.size)
        assertTrue(written.isEmpty())
        wait { writer.finish() }
    }

    @Test
    fun `写完的时刻 - 每写进一批报一次当时的时间；没写进去的不报`() {
        val writer = writer()
        val flow = flow()
        flow.addUp(1)
        wallNow = 5_000
        wait { writer.writeNow() }
        assertEquals(listOf(5_000L), written.toList())

        // 没有新东西: 不报。
        wallNow = 6_000
        wait { writer.writeNow() }
        assertEquals(listOf(5_000L), written.toList())

        flow.addUp(1)
        wallNow = 7_000
        wait { writer.writeNow() }
        flow.addUp(1)
        wallNow = 8_000
        wait { writer.finish() }
        assertEquals(listOf(5_000L, 7_000L, 8_000L), written.toList())

        // 会话不在了: 这一批没写进去，不报。
        val gone = FakeStore().apply { sessionGone = true }
        val reported = CopyOnWriteArrayList<Long>()
        val other = FlowWriter(recorder, CaptureSessions(gone), 7, scope, onWritten = { reported += it }) { failures += it }
        flow(port = 8443).addUp(1)
        wait { other.writeNow() }
        assertTrue(reported.isEmpty())
        assertEquals(listOf(StopReason.RECORD_DELETED), failures.toList())
    }

    // ---------------------------------------------------------------- 会话的开始、结束、给上一次收尾

    @Test
    fun `进程刚启动、还没开始过抓包 - 给以前没结束的会话收尾`() {
        assertEquals(2, wait { sessions.closeLeftovers() })
        assertEquals(listOf("closeUnfinished"), store.log.toList())
    }

    @Test
    fun `这个进程里开始过抓包以后 - 收尾什么都不做，不会把正在抓的这一次关掉`() {
        val id = wait { sessions.begin(CaptureScope.All) }
        assertEquals(7L, id)
        assertEquals(0, wait { sessions.closeLeftovers() })
        // 抓完以后也一样: 这个进程里的会话都是自己结束的。
        assertTrue(wait { sessions.end(id) })
        assertEquals(0, wait { sessions.closeLeftovers() })
        assertEquals(listOf("start *", "end 7"), store.log.toList())
    }

    @Test
    fun `收尾和开始同时来 - 一个做完才轮到另一个`() {
        // 收尾卡在存储里的时候来了一次开始: 开始要等收尾做完，这样收尾关不到新开始的这一次。
        val gate = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val slow = object : CaptureStore by store {
            override suspend fun closeUnfinished(): Int {
                entered.complete(Unit)
                gate.await()
                return store.closeUnfinished()
            }
        }
        val sessions = CaptureSessions(slow)
        val closing = scope.launch { sessions.closeLeftovers() }
        wait { entered.await() }
        val beginning = scope.launch { sessions.begin(CaptureScope.Selected(setOf("com.example.app"))) }
        Thread.sleep(100)
        assertTrue(store.log.isEmpty())
        gate.complete(Unit)
        wait {
            closing.join()
            beginning.join()
        }
        assertEquals("closeUnfinished", store.log.first())
        assertTrue(store.log[1].startsWith("start "))
    }
}
