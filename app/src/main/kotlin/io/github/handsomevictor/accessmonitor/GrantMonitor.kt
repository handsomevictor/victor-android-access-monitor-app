package io.github.handsomevictor.accessmonitor

import androidx.compose.runtime.Stable
import io.github.handsomevictor.accessmonitor.data.gateway.GrantGateway
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 本 App 自己的各项授权现在有没有。整个 App 共用一个，引导页、横幅、设置页看到的是同一份。
 *
 * 只在有事发生时才看一次: App 回到前台、窗口重新拿到焦点（系统的授权弹窗关掉以后）、用户点"检查"。
 * 没有定时，没有轮询（省电的硬性要求）。所以用 ADB 授权以后，要回到 App 或点一下"检查"才会更新。
 *
 * @param read 问系统一次。几次很快的系统调用，在 [dispatcher] 上做，不占主线程。
 * @param onGained 有一项"读数据要用的授权"从没有变成有了: 这时数据库里还是"读不到"，要马上刷新一次。
 */
// 整个 App 只有一个，不会被换掉；对外只有不会变的 Flow 和方法。标成稳定，界面拿着它不会因此多重画。
@Stable
class GrantMonitor(
    private val scope: CoroutineScope,
    private val read: () -> Grants,
    private val onGained: () -> Unit,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(gateway: GrantGateway, refresher: Refresher, scope: CoroutineScope) : this(
        scope = scope,
        read = gateway::current,
        onGained = refresher::manual,
    )

    private val _state = MutableStateFlow<Grants?>(null)

    /** null 表示还没看过。 */
    val state: StateFlow<Grants?> = _state.asStateFlow()

    private val _bannerDismissed = MutableStateFlow(false)

    /** 用户把"授权缺失"的横幅关掉了。只管到 App 下次启动。 */
    val bannerDismissed: StateFlow<Boolean> = _bannerDismissed.asStateFlow()

    private var checking = false

    /** 看一次。上一次还没看完就不重复看。只在主线程上调。 */
    fun check() {
        if (checking) return
        checking = true
        scope.launch(Dispatchers.Main.immediate) {
            try {
                val now = withContext(dispatcher) { read() }
                val before = _state.value
                _state.value = now
                // 第一次看不算"变成有了": 那时候进入前台的刷新自己会读。
                if (before != null && gained(before, now)) onGained()
            } catch (_: RuntimeException) {
                // 系统调用失败: 保持原来的状态，下次再看。
            } finally {
                checking = false
            }
        }
    }

    fun dismissBanner() {
        _bannerDismissed.value = true
    }

    private fun gained(before: Grants, now: Grants): Boolean =
        (!before.appOpsStats && now.appOpsStats) || (!before.usageAccess && now.usageAccess)
}
