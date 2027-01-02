package io.github.handsomevictor.accessmonitor.capture

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 抓包的入口: 开始、停止，和给界面观察的状态。整个进程只有一个（[instance]）。
 *
 * - [start]: 先做 [StartGate] 的判断，过了才启动服务。结果马上返回；之后的进展看 [state]。
 * - [stop]: 让正在跑的服务收尾。
 * - [writeNow]: 让正在跑的服务把攒着的记录马上写进库（界面上的"刷新"）。
 * - [state]: 空闲、要先请求同意、被拒绝、正在开始、正在抓、正在收尾、停了。
 *
 * 抓包只能由用户手动开始: 这里没有任何自己开始的路径，服务也不会被系统重新拉起来。
 */
class CaptureController internal constructor() {

    private val mutableState = MutableStateFlow<CaptureState>(CaptureState.Idle)

    /** 现在的状态。 */
    val state: StateFlow<CaptureState> = mutableState.asStateFlow()

    // 正在跑的服务。它在自己的 onCreate / onDestroy 里登记和注销。
    @Volatile
    private var service: CaptureVpnService? = null

    /**
     * 开始一次抓包。要在本应用的页面在前台的时候调（系统不让后台的应用启动服务）。
     *
     * 返回 [StartResult.NeedsConsent] 时: 用 [consentIntent] 请用户在系统的确认框里点同意，之后再调一次。
     */
    fun start(context: Context, request: CaptureRequest): StartResult {
        val app = context.applicationContext
        synchronized(this) {
            val decision = StartGate.check(
                busy = mutableState.value.busy,
                hasNetworkPermission = { hasNetworkPermission(app) },
                otherVpnActive = { otherVpnActive(app) },
                consentGiven = { VpnService.prepare(app) == null },
            )
            when (decision) {
                is StartDecision.Refused -> {
                    // 已经在抓的时候被拒绝，状态还是"正在抓"，不盖掉它。
                    if (decision.reason != StartRefusal.ALREADY_RUNNING) mutableState.value = CaptureState.Refused(decision.reason)
                    return StartResult.Refused(decision.reason)
                }
                StartDecision.NeedsConsent -> {
                    mutableState.value = CaptureState.NeedsConsent
                    return StartResult.NeedsConsent
                }
                StartDecision.Go -> Unit
            }
            mutableState.value = CaptureState.Starting(request.scope)
            try {
                app.startService(CaptureVpnService.startIntent(app, request))
            } catch (_: IllegalStateException) {
                // 本应用不在前台，系统不让启动服务。
                mutableState.value = CaptureState.Refused(StartRefusal.NOT_IN_FOREGROUND)
                return StartResult.Refused(StartRefusal.NOT_IN_FOREGROUND)
            }
            return StartResult.Started
        }
    }

    /** 请用户允许本应用建 VPN 用的 Intent（系统的确认框）。已经允许过是 null。 */
    fun consentIntent(context: Context): Intent? = VpnService.prepare(context.applicationContext)

    /** 停止正在进行的抓包。没有在抓时什么都不做，返回 false。 */
    fun stop(): Boolean {
        val running = service ?: return false
        return running.requestStop(StopReason.USER)
    }

    /**
     * 把正在进行的这次抓包攒着的记录马上写进库，写完才返回。没有新东西可写时也正常返回。
     * 没有在抓时什么都不做，返回 false。
     *
     * 可以在主线程上调: 这里只是等，写库在服务自己的后台协程上。
     */
    suspend fun writeNow(): Boolean {
        val running = service ?: return false
        return running.writeNow()
    }

    internal fun attach(running: CaptureVpnService) {
        service = running
    }

    internal fun detach(running: CaptureVpnService) {
        if (service === running) service = null
    }

    internal fun update(next: CaptureState) {
        mutableState.value = next
    }

    /**
     * 编号是 [sessionId] 的这次抓包刚把一批记录写进了库，时刻是 [at]。
     *
     * 只在状态还是"正在抓这一次"时记上。写库的协程和收尾的协程不是同一个，
     * 所以用比较再换的办法改: 这边读到"正在抓"以后那边换成了"正在收尾"，不会被这边盖回去。
     */
    internal fun written(sessionId: Long, at: Long) {
        mutableState.update { current ->
            if (current is CaptureState.Running && current.sessionId == sessionId) current.copy(lastWrittenAt = at) else current
        }
    }

    companion object {
        /** 整个进程共用的那一个。 */
        val instance: CaptureController by lazy { CaptureController() }

        internal fun hasNetworkPermission(context: Context): Boolean =
            context.checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_GRANTED

        /**
         * 有没有别的 VPN 连着。调这个函数时本应用自己的 VPN 一定没有在跑，所以看到的 VPN 都是别人的。
         *
         * 要看全部的网络，不能只看"现在默认用的那张": 只给一部分应用用的 VPN 不会是本应用的默认网络，
         * 但开始抓包一样会把它挤掉。
         */
        @Suppress("DEPRECATION") // allNetworks: 没有别的同步的办法能列出全部网络；只在用户点开始的那一刻调一次。
        internal fun otherVpnActive(context: Context): Boolean {
            val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
            return try {
                connectivity.allNetworks.any { network ->
                    connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                }
            } catch (_: SecurityException) {
                // 读不了网络的状态: 不知道有没有。不把"不知道"说成"有"，后面建 VPN 时系统自己会把关。
                false
            }
        }
    }
}
