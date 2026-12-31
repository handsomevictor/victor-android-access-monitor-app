package io.github.handsomevictor.accessmonitor.capture

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * 把 [FlowRecorder] 攒的行写进数据库。
 *
 * 一次只写一批，按先后: 读网卡的线程说"该写了"（[request]），这里的协程去取一批、写完，再等下一次。
 * 写的时候又来的请求合成一次（下一批会把这段时间新增的都带上）。
 *
 * 存储说这次会话不在了（用户删了这一次，或者清除了全部数据）: 报告 [StopReason.RECORD_DELETED]，之后不再写。
 * 写的时候出错（磁盘满之类）: 报告 [StopReason.STORAGE_ERROR]，之后不再写。两种都由调用方把抓包停掉。
 */
internal class FlowWriter(
    private val recorder: FlowRecorder,
    private val sessions: CaptureSessions,
    private val sessionId: Long,
    scope: CoroutineScope,
    private val onFailed: (StopReason) -> Unit,
) {
    private val requests = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    private var failed = false

    private val job: Job = scope.launch {
        for (request in requests) write(final = false)
    }

    /** 该写一批了。任何线程都可以调，马上返回。 */
    fun request() {
        requests.trySend(Unit)
    }

    /** 抓包结束: 等正在写的那一批写完，再把剩下的全部写掉。 */
    suspend fun finish() {
        requests.close()
        job.join()
        write(final = true)
    }

    private suspend fun write(final: Boolean) {
        val rows = recorder.collect(final)
        if (rows.isEmpty() || failed) return
        val stored = try {
            sessions.recordRows(sessionId, rows)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
            onFailed(StopReason.STORAGE_ERROR)
            return
        }
        if (!stored) {
            failed = true
            onFailed(StopReason.RECORD_DELETED)
        }
    }
}
