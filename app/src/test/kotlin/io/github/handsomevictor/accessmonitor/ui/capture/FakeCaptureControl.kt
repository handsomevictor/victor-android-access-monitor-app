package io.github.handsomevictor.accessmonitor.ui.capture

import android.content.Intent
import io.github.handsomevictor.accessmonitor.capture.CaptureRequest
import io.github.handsomevictor.accessmonitor.capture.CaptureState
import io.github.handsomevictor.accessmonitor.capture.StartResult
import io.github.handsomevictor.accessmonitor.capture.StopReason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 测试里顶替抓包服务的那一个: 不建 VPN，只记下界面让它做了什么，状态由测试自己摆。
 *
 * 状态的变化照真的来: 开始成了先是"正在开始"；要同意时是"等同意"；被拒绝时是"拒绝"；停止时从"正在抓"变成"正在停止"。
 */
internal class FakeCaptureControl(initial: CaptureState = CaptureState.Idle) : CaptureControl {

    /** 现在的状态。测试直接改它，模拟抓包的服务那边的变化（开始抓了、到时间了、被系统断开了）。 */
    val current = MutableStateFlow(initial)
    override val state: StateFlow<CaptureState> = current

    /** 下一次点开始时回答什么。 */
    var answer: StartResult = StartResult.Started

    /** 界面每一次请求开始时给的参数。 */
    val requests = ArrayList<CaptureRequest>()

    /** 界面请求停止了几次。 */
    var stops = 0

    /** 系统的确认框。null 是已经允许过，不用再问。 */
    var consent: Intent? = Intent("example.consent")

    override fun start(request: CaptureRequest): StartResult {
        requests += request
        val answer = answer
        current.value = when (answer) {
            StartResult.Started -> CaptureState.Starting(request.scope)
            StartResult.NeedsConsent -> CaptureState.NeedsConsent
            is StartResult.Refused -> CaptureState.Refused(answer.reason)
        }
        return answer
    }

    override fun stop(): Boolean {
        stops++
        val running = current.value as? CaptureState.Running ?: return false
        current.value = CaptureState.Stopping(StopReason.USER, running.sessionId)
        return true
    }

    override fun consentIntent(): Intent? = consent

    /** 界面要求"马上写"了几次。 */
    var writes = 0

    /** 不是 null 时，"马上写"要等它放行才返回（模拟写库要花一点时间）。 */
    var writeGate: CompletableDeferred<Unit>? = null

    /** "马上写"写完以后状态里记的时刻。null 是这一次没有新东西可写，时刻不变。 */
    var writtenAt: Long? = null

    override suspend fun writeNow(): Boolean {
        writes++
        writeGate?.await()
        val running = current.value as? CaptureState.Running ?: return false
        writtenAt?.let { current.value = running.copy(lastWrittenAt = it) }
        return true
    }
}
