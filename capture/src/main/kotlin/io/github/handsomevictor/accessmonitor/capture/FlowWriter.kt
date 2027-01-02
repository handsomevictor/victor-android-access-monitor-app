package io.github.handsomevictor.accessmonitor.capture

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * 把 [FlowRecorder] 攒的行写进数据库。
 *
 * 一次只写一批，按先后: 读网卡的线程说"该写了"（[request]），这里的协程去取一批、写完，再等下一次。
 * 写的时候又来的请求合成一次（下一批会把这段时间新增的都带上）。
 *
 * 界面上的"刷新"（[writeNow]）也走这条路: 它发一次一样的请求，再等到这个请求之后开始的那一批写完。
 * 所以取记录的永远只有这一个协程，不会有两处同时取。
 *
 * 存储说这次会话不在了（用户删了这一次，或者清除了全部数据）: 报告 [StopReason.RECORD_DELETED]，之后不再写。
 * 写的时候出错（磁盘满之类）: 报告 [StopReason.STORAGE_ERROR]，之后不再写。两种都由调用方把抓包停掉。
 */
internal class FlowWriter(
    private val recorder: FlowRecorder,
    private val sessions: CaptureSessions,
    private val sessionId: Long,
    scope: CoroutineScope,
    /** 有一批记录写进了存储。参数是写完时的墙上时间。没有东西可写的那些次不调。 */
    private val onWritten: (Long) -> Unit = {},
    private val onFailed: (StopReason) -> Unit,
) {
    private val requests = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    private var failed = false

    // 一共有过几次"马上写"，和其中前几次已经办完了。请求是合并的，所以不能一个请求对一个回执:
    // 每一批开始取记录之前先读一下"到现在为止有过几次"，写完以后这几次就都算办完了。
    private val asked = AtomicLong()
    private val served = MutableStateFlow(0L)

    private val job: Job = scope.launch {
        for (request in requests) {
            val upTo = asked.get()
            write(final = false)
            served.value = upTo
        }
    }.also { writing ->
        // 这个协程被取消了（不是正常结束）: 不会再有人写，也不让等着的人一直等。
        writing.invokeOnCompletion { cause -> if (cause != null) served.value = Long.MAX_VALUE }
    }

    /** 该写一批了。任何线程都可以调，马上返回。 */
    fun request() {
        requests.trySend(Unit)
    }

    /**
     * 马上写一批，等它写完才返回。没有新东西可写、之前已经写失败、抓包已经结束，都正常返回，不会一直等。
     *
     * 任何线程都可以调。调用的一方只是等，取记录和写库都在这个类自己的协程上。
     */
    suspend fun writeNow() {
        val mine = asked.incrementAndGet()
        request()
        served.first { it >= mine }
    }

    /** 抓包结束: 等正在写的那一批写完，再把剩下的全部写掉。 */
    suspend fun finish() {
        requests.close()
        job.join()
        try {
            write(final = true)
        } finally {
            // 之后不会再写了: 还在等"马上写"的都放行。
            served.value = Long.MAX_VALUE
        }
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
            return
        }
        onWritten(recorder.wallNow())
    }
}
