package io.github.handsomevictor.accessmonitor

import io.github.handsomevictor.accessmonitor.data.refresh.RefreshOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 界面触发的刷新: 什么时候算"正在刷新"，什么时候算失败，同一时间只跑一个。 */
class RefresherTest {

    private var staleCalls = 0
    private var nowCalls = 0
    private var gate = CompletableDeferred<Unit>()
    private var failure: Exception? = null

    private suspend fun work(): RefreshOutcome? {
        gate.await()
        failure?.let { throw it }
        return null
    }

    // 不切线程: 每一步都在调用的那一刻跑到下一个挂起点，测试里不用等。
    private val refresher = Refresher(
        scope = CoroutineScope(Dispatchers.Unconfined),
        refreshIfStale = { staleCalls++; work() },
        refreshNow = { nowCalls++; work() },
    )

    @Test
    fun `刷新期间是正在刷新，跑完以后不是`() {
        assertEquals(RefreshState(running = false, failed = false), refresher.state.value)
        refresher.manual()
        assertEquals(RefreshState(running = true, failed = false), refresher.state.value)
        gate.complete(Unit)
        assertEquals(RefreshState(running = false, failed = false), refresher.state.value)
        assertEquals(0 to 1, staleCalls to nowCalls)
    }

    @Test
    fun `等空闲 - 没在刷新时马上返回，在刷新时等到它结束`() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var returned = 0
        scope.launch { assertTrue(refresher.awaitIdle(LONG_MS)); returned++ }
        assertEquals("没在刷新，应该马上返回", 1, returned)

        refresher.manual()
        scope.launch { assertTrue(refresher.awaitIdle(LONG_MS)); returned++ }
        assertFalse("刷新还没结束就返回了", returned == 2)
        gate.complete(Unit)
        assertTrue("刷新结束以后应该返回", returned == 2)
    }

    @Test(timeout = 10_000)
    fun `等空闲 - 刷新一直不结束时，到时限就返回 false，不会永远等下去`() = runBlocking {
        refresher.manual()
        assertFalse(refresher.awaitIdle(timeoutMs = 50))
        assertTrue("刷新本身不受影响，还在跑", refresher.state.value.running)
    }

    private companion object {
        /** 足够长: 测试里不会真的等到。 */
        const val LONG_MS = 60_000L
    }

    @Test
    fun `进入前台走的是太近就不刷的那一个`() {
        gate.complete(Unit)
        refresher.onForeground()
        assertEquals(1 to 0, staleCalls to nowCalls)
        assertEquals(RefreshState(), refresher.state.value)
    }

    @Test
    fun `已经在跑的时候再触发，不会再起一个`() {
        refresher.manual()
        refresher.manual()
        refresher.onForeground()
        assertEquals(0 to 1, staleCalls to nowCalls)
        gate.complete(Unit)
        refresher.manual()
        assertEquals(0 to 2, staleCalls to nowCalls)
    }

    @Test
    fun `刷新抛了异常算失败；下一次成功以后失败的标记就没了`() {
        failure = IllegalStateException("database is broken")
        gate.complete(Unit)
        refresher.manual()
        assertEquals(RefreshState(running = false, failed = true), refresher.state.value)
        failure = null
        refresher.manual()
        assertEquals(RefreshState(running = false, failed = false), refresher.state.value)
    }
}
