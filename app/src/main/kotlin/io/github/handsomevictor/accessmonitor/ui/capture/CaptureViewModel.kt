package io.github.handsomevictor.accessmonitor.ui.capture

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.handsomevictor.accessmonitor.core.capture.AppGroup
import io.github.handsomevictor.accessmonitor.core.capture.CaptureViews
import io.github.handsomevictor.accessmonitor.core.capture.SessionLine
import io.github.handsomevictor.accessmonitor.data.repo.CaptureRepository
import io.github.handsomevictor.accessmonitor.data.repo.MonitorRepository
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 抓包页要显示的内容: 以前的每一次抓包。 */
@Immutable
data class CaptureUiState(
    /** 数据库的第一批结果还没到。 */
    val loading: Boolean = true,

    /** 算这一屏内容时是哪一天（按手机的时区，从 1970-01-01 起的第几天），用来写"今天""昨天"。 */
    val today: Long = 0,

    /** 以前的抓包，新的在前。 */
    val sessions: List<SessionLine> = emptyList(),
)

/** 抓包结果页里的一个应用，和它在这次抓包里的连接。 */
@Immutable
data class SessionAppUi(
    /** 显示用的名称。应用列表里查不到名称时是包名；"认不出是哪个应用"的那一组是 null。 */
    val name: String?,
    val versionCode: Long,
    val group: AppGroup,
) {
    /** 包名。"认不出是哪个应用"的那一组是 null。 */
    val packageName: String? get() = group.packageName
}

/** 抓包结果页要显示的全部内容。 */
@Immutable
data class SessionUiState(
    /** 这是哪一次抓包的内容。页面用它判断拿到的是不是自己要的那一次。 */
    val sessionId: Long? = null,

    /** 数据库的第一批结果还没到。 */
    val loading: Boolean = true,
    val today: Long = 0,

    /** 这次抓包的概况。库里没有这一次（比如已经删除）时是 null。 */
    val session: SessionLine? = null,

    /** 按应用分组，流量多的在前；认不出是哪个应用的那一组在最后。 */
    val apps: List<SessionAppUi> = emptyList(),
)

/**
 * 抓包页和抓包结果页的状态。只读库里已经存着的记录。
 *
 * 整个 App 只有一个，[showSession] 决定结果页现在看哪一次。调用之后、新内容到之前，[session] 里还是上一次的:
 * 用 [SessionUiState.sessionId] 区分。
 *
 * 把记录整理成一行一行（按应用分组、按域名合并、合计）是纯计算，在 [compute] 上做，不占主线程。
 */
@OptIn(ExperimentalCoroutinesApi::class)
// 整个 App 只有一个，不会被换掉；对外只有不会变的 Flow 和方法。标成稳定，界面拿着它不会因此多重画。
@Stable
class CaptureViewModel(
    private val captures: CaptureRepository,
    repository: MonitorRepository,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    compute: CoroutineDispatcher = Dispatchers.Default,
    started: SharingStarted = SharingStarted.WhileSubscribed(STOP_AFTER_MS),
) : ViewModel() {

    private val target = MutableStateFlow<Long?>(null)

    /** 抓包页: 以前的每一次抓包。 */
    val history: StateFlow<CaptureUiState> = combine(captures.sessions, captures.allFlows) { sessions, flows ->
        CaptureUiState(loading = false, today = today(), sessions = CaptureViews.sessionLines(sessions, flows))
    }.flowOn(compute).stateIn(viewModelScope, started, CaptureUiState())

    /** 抓包结果页: [showSession] 选的那一次。 */
    val session: StateFlow<SessionUiState> = target.flatMapLatest { id ->
        if (id == null) {
            flowOf(SessionUiState())
        } else {
            combine(captures.session(id), captures.flows(id), repository.apps) { session, flows, apps ->
                if (session == null) return@combine SessionUiState(sessionId = id, loading = false, today = today())
                val installed = apps.associate { it.app.packageName to it.app }
                val result = CaptureViews.result(session, flows)
                SessionUiState(
                    sessionId = id,
                    loading = false,
                    today = today(),
                    session = result.session,
                    apps = result.apps.map { group ->
                        val record = group.packageName?.let(installed::get)
                        SessionAppUi(
                            // 已经卸载的、应用列表里还没有的，查不到名称: 写包名。
                            name = group.packageName?.let { record?.label?.ifBlank { it } ?: it },
                            versionCode = record?.versionCode ?: 0,
                            group = group,
                        )
                    },
                )
            }
        }
    }.flowOn(compute).stateIn(viewModelScope, started, SessionUiState())

    /** 看这一次抓包的结果。 */
    fun showSession(id: Long) {
        target.value = id
    }

    /** 删除一次抓包的记录（连同它记到的全部连接）。删完以后列表和结果页自己会跟着变。 */
    fun delete(id: Long) {
        // 那一次已经不在了时返回 false: 结果一样，不用另外处理。
        viewModelScope.launch { val _ = captures.delete(id) }
    }

    private fun today(): Long = Instant.ofEpochMilli(clock()).atZone(zone()).toLocalDate().toEpochDay()

    companion object {
        /** 页面不显示以后，再等这么久才停止订阅数据库（转屏、切到别的页面马上回来时不用重新查）。 */
        const val STOP_AFTER_MS: Long = 5_000

        fun factory(captures: CaptureRepository, repository: MonitorRepository): ViewModelProvider.Factory =
            viewModelFactory { initializer { CaptureViewModel(captures, repository) } }
    }
}
