package io.github.handsomevictor.accessmonitor

import io.github.handsomevictor.accessmonitor.data.refresh.RefreshOutcome
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshTrigger
import io.github.handsomevictor.accessmonitor.data.repo.MonitorRepository
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 刷新现在的状态，给界面显示用。 */
data class RefreshState(
    /** 正在刷新（由界面触发的那些）。 */
    val running: Boolean = false,

    /** 最近一次刷新整个失败了。某个数据源读不到不算失败，那是另外说明的。 */
    val failed: Boolean = false,
)

/**
 * 界面触发的刷新。整个 App 共用一个，所以各个页面看到的"正在刷新"是一致的。
 *
 * 只有两个时机: App 进入前台（距上次刷新超过 15 分钟才真的刷新），用户手动下拉。没有定时，没有轮询。
 * 刷新在 [scope] 里跑，不跟着某个页面走: 页面关了，已经开始的刷新照常跑完。
 */
class Refresher(
    private val scope: CoroutineScope,

    /** 进入前台时做的事: 上次刷新太近就什么都不做（返回 null）。 */
    private val refreshIfStale: suspend () -> RefreshOutcome?,

    /** 马上刷新一次。 */
    private val refreshNow: suspend () -> RefreshOutcome?,
) {
    constructor(repository: MonitorRepository, scope: CoroutineScope) : this(
        scope = scope,
        refreshIfStale = { repository.refreshIfStale() },
        refreshNow = { repository.refresh(RefreshTrigger.MANUAL) },
    )

    private val _state = MutableStateFlow(RefreshState())
    val state: StateFlow<RefreshState> = _state.asStateFlow()

    /** App 进入前台时调用。 */
    fun onForeground() = start(refreshIfStale)

    /** 用户下拉刷新、点"重试"时调用。 */
    fun manual() = start(refreshNow)

    /**
     * 等正在跑的那一次刷新结束，最多等 [timeoutMs] 毫秒。现在没有在跑就马上返回。
     *
     * 诊断用它: 刷新跑到一半时去数数据库里有多少东西，数出来的是半截的数。
     *
     * @return 刷新结束了（或者本来就没在跑）是 true；等到时限还在跑是 false。
     */
    suspend fun awaitIdle(timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) { state.first { !it.running } } != null

    private fun start(refresh: suspend () -> RefreshOutcome?) {
        // 已经有一次在跑就不再起一个: 结果是一样的。
        if (_state.value.running) return
        _state.update { it.copy(running = true) }
        scope.launch {
            val failed = try {
                // 结果不用看: 读到了什么都在数据库里，哪个数据源读不到也记在那里。这里只关心有没有整个失败。
                val _ = refresh()
                false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                true
            }
            _state.value = RefreshState(running = false, failed = failed)
        }
    }
}
