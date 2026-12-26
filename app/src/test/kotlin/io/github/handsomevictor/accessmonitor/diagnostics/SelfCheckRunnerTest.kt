package io.github.handsomevictor.accessmonitor.diagnostics

import io.github.handsomevictor.accessmonitor.Refresher
import io.github.handsomevictor.accessmonitor.data.diag.SelfCheck
import io.github.handsomevictor.accessmonitor.data.diag.SelfCheckReport
import io.github.handsomevictor.accessmonitor.data.diag.StoreStatus
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshOutcome
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 诊断排在界面触发的刷新后面；刷新卡住时诊断照样跑；结果存成文件。 */
class SelfCheckRunnerTest {

    private val gate = CompletableDeferred<Unit>()

    private suspend fun blocked(): RefreshOutcome? {
        gate.await()
        return null
    }

    private val refresher = Refresher(
        scope = CoroutineScope(Dispatchers.Unconfined),
        refreshIfStale = { blocked() },
        refreshNow = { blocked() },
    )
    private val report = SelfCheckReport(
        time = 1,
        sdk = 37,
        grants = Grants(appOpsStats = false, usageAccess = false, notifications = false),
        items = emptyList(),
        job = null,
        store = StoreStatus(apps = 0, snapshots = 0, lastSnapshotTime = null, lastSnapshotTrigger = null, findings = 0),
    )

    @Volatile
    private var checks = 0
    private val directory = File("build/tmp/selfcheck-runner-test").apply { mkdirs() }

    private fun runner(waitMs: Long) = SelfCheckRunner(refresher, check = { checks++; report }, directory = { directory }, waitMs = waitMs)

    @Test
    fun `没有刷新在跑 - 马上跑诊断，结果存成文件`() = runBlocking {
        val file = File(directory, SelfCheck.FILE_NAME)
        check(!file.exists() || file.delete())
        assertSame(report, runner(waitMs = 60_000).run())
        assertEquals(1, checks)
        assertEquals(SelfCheck.toJson(report), file.readText())
    }

    @Test
    fun `刷新正在跑 - 等它结束才开始诊断`() = runBlocking {
        refresher.manual()
        val running = async(Dispatchers.Default) { runner(waitMs = 60_000).run() }
        // 不等的话，诊断在这 300 毫秒里早就跑完了。
        delay(300)
        assertEquals("刷新还没结束，诊断就开始了", 0, checks)
        gate.complete(Unit)
        assertSame(report, running.await())
        assertEquals(1, checks)
    }

    @Test(timeout = 10_000)
    fun `刷新卡住了 - 等到时限以后诊断照样跑`() = runBlocking {
        refresher.manual()
        assertSame(report, runner(waitMs = 50).run())
        assertEquals(1, checks)
        assertTrue("刷新还在跑", refresher.state.value.running)
    }

    @Test
    fun `存不下来不算错`() = runBlocking {
        // 目录的位置上是一个文件，写不进去。
        val blocked = File(directory, "not-a-directory").apply { writeText("x") }
        val runner = SelfCheckRunner(refresher, check = { report }, directory = { blocked })
        assertSame(report, runner.run())
    }
}
