package io.github.handsomevictor.accessmonitor.ui.capture

import android.content.Context
import android.content.Intent
import io.github.handsomevictor.accessmonitor.capture.CaptureController
import io.github.handsomevictor.accessmonitor.capture.CaptureRequest
import io.github.handsomevictor.accessmonitor.capture.CaptureState
import io.github.handsomevictor.accessmonitor.capture.StartResult
import kotlinx.coroutines.flow.StateFlow

/**
 * 界面手里的抓包开关: 开始、停止、请系统问一次"允许建 VPN 吗"，和现在的状态。
 *
 * 界面只认这个接口，不直接碰 [CaptureController]: 测试里换成假的，就能把每一种状态和每一种拒绝摆出来。
 */
interface CaptureControl {

    /** 现在的状态。只在有事发生时变，不是定时刷新的。 */
    val state: StateFlow<CaptureState>

    /** 开始一次抓包。结果马上返回；之后的进展看 [state]。 */
    fun start(request: CaptureRequest): StartResult

    /** 停止正在进行的抓包。没有在抓时什么都不做，返回 false。 */
    fun stop(): Boolean

    /** 系统的"允许建 VPN"确认框。已经允许过是 null。 */
    fun consentIntent(): Intent?

    /**
     * 把正在进行的这次抓包攒着的记录马上写进库，写完才返回；没有新东西可写时也正常返回。
     * 没有在抓时什么都不做，返回 false。可以在主线程上调: 这里只是等，写库在抓包服务自己的后台协程上。
     */
    suspend fun writeNow(): Boolean
}

/** 正式的实现: 交给整个进程共用的那一个 [CaptureController]。 */
class SystemCaptureControl(
    context: Context,
    private val controller: CaptureController = CaptureController.instance,
) : CaptureControl {

    private val appContext: Context = context.applicationContext

    override val state: StateFlow<CaptureState> get() = controller.state

    override fun start(request: CaptureRequest): StartResult = controller.start(appContext, request)

    override fun stop(): Boolean = controller.stop()

    override fun consentIntent(): Intent? = controller.consentIntent(appContext)

    override suspend fun writeNow(): Boolean = controller.writeNow()
}
