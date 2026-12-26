package io.github.handsomevictor.accessmonitor.ui.detail

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.handsomevictor.accessmonitor.core.detail.DetailSummary
import io.github.handsomevictor.accessmonitor.core.detail.PermissionSections
import io.github.handsomevictor.accessmonitor.core.model.AppComponents
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.data.refresh.Sources
import io.github.handsomevictor.accessmonitor.data.repo.MonitorRepository
import io.github.handsomevictor.accessmonitor.data.repo.StoredFinding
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

/** 一条提示，和它的状态。 */
@Immutable
data class FindingUi(
    val rule: RuleId,
    val severity: Severity,

    /** 级别被调低了（系统预装的组件）。 */
    val downgraded: Boolean,
    val evidence: List<Evidence>,
    val firstSeen: Long,

    /** 用户标了"我信任"。 */
    val trusted: Boolean,
)

/** 一项特殊权限现在读不到，以及原因。 */
@Immutable
data class SpecialUnreadableUi(val type: SpecialAccessType, val reason: Reading.Reason)

/** "声明的服务和开机自启接收器"读得怎么样。用户展开"技术信息"时才去读。 */
@Immutable
sealed interface ComponentsUi {
    data object Idle : ComponentsUi
    data object Loading : ComponentsUi
    data class Loaded(val components: AppComponents) : ComponentsUi
    data class Unreadable(val reason: Reading.Reason) : ComponentsUi
}

/** 详情页要显示的全部内容。 */
@Immutable
data class AppDetailUiState(
    /** 这是哪个 App 的内容。页面用它判断拿到的是不是自己要的那一个。 */
    val packageName: String? = null,

    /** 数据库的第一批结果还没到。 */
    val loading: Boolean = true,

    /** 基本信息。数据库里没有这个 App 时是 null。 */
    val app: AppRecord? = null,

    /** 本 App 第一次见到它的时间。 */
    val firstSeen: Long = 0,

    /** 卸载的时间。还装着时是 null。 */
    val removedAt: Long? = null,

    /** 最上面的摘要。 */
    val summary: DetailSummary = DetailSummary.EMPTY,

    /** 提示: 没信任的在前，严重的在前。 */
    val findings: List<FindingUi> = emptyList(),
    val permissions: PermissionSections = PermissionSections(emptyList(), emptyList(), emptyList()),

    /** 开着的特殊权限。 */
    val special: List<SpecialAccessType> = emptyList(),
    val specialUnreadable: List<SpecialUnreadableUi> = emptyList(),

    /** 访问记录现在读不到的原因。读得到时是 null。 */
    val accessUnreadable: Reading.Reason? = null,
    val components: ComponentsUi = ComponentsUi.Idle,
)

/**
 * 详情页的状态。整个 App 只有一个，[show] 决定现在看哪个 App。
 * 调用 [show] 之后、新内容到之前，[state] 里还是上一个 App 的: 用 [AppDetailUiState.packageName] 区分。
 *
 * 数据来自数据库（先显示缓存）。只有"声明的服务和开机自启接收器"是现读的，而且等用户展开"技术信息"才读。
 */
@OptIn(ExperimentalCoroutinesApi::class)
// 整个 App 只有一个，不会被换掉；对外只有不会变的 Flow 和方法。标成稳定，界面拿着它不会因此多重画。
@Stable
class AppDetailViewModel(
    private val repository: MonitorRepository,
    compute: CoroutineDispatcher = Dispatchers.Default,
    started: SharingStarted = SharingStarted.WhileSubscribed(STOP_AFTER_MS),
) : ViewModel() {

    private val target = MutableStateFlow<String?>(null)

    /** 现读的组件，记着是哪个 App 的: 换了 App 以后旧的结果不能显示出来。 */
    private val components = MutableStateFlow<Pair<String, ComponentsUi>?>(null)

    val state: StateFlow<AppDetailUiState> = target.flatMapLatest { name ->
        if (name == null) {
            flowOf(AppDetailUiState())
        } else {
            combine(
                repository.app(name),
                repository.ops(name),
                repository.findingsOf(name),
                repository.sources,
                components,
            ) { detail, ops, findings, sources, loaded ->
                val sections = PermissionSections.build(detail?.permissions.orEmpty(), ops, detail?.deniedSince.orEmpty())
                val special = detail?.specialAccess.orEmpty().sorted()
                AppDetailUiState(
                    packageName = name,
                    loading = false,
                    app = detail?.app,
                    firstSeen = detail?.firstSeen ?: 0,
                    removedAt = detail?.removedAt,
                    summary = DetailSummary.build(
                        alerts = findings.map { DetailSummary.Alert(it.finding.rule, it.finding.severity, it.trusted) },
                        sections = sections,
                        special = special,
                    ),
                    findings = findings.sortedWith(FINDING_ORDER).map(::finding),
                    permissions = sections,
                    special = special,
                    specialUnreadable = SpecialAccessType.entries.mapNotNull { type ->
                        sources[Sources.special(type)]?.unavailable?.let { SpecialUnreadableUi(type, it.reason) }
                    },
                    accessUnreadable = sources[Sources.APP_OPS]?.unavailable?.reason,
                    components = loaded?.takeIf { it.first == name }?.second ?: ComponentsUi.Idle,
                )
            }
            // 这里不先发一个"加载中": 离开页面一会儿再回来时会重新订阅，那样页面会闪一下，展开的地方和滚动位置都丢掉。
            // 换 App 时手里还是上一个 App 的内容，由页面按 packageName 判断（见 AppDetailPage）。
        }
    }.flowOn(compute).stateIn(viewModelScope, started, AppDetailUiState())

    /** 看这个 App。 */
    fun show(packageName: String) {
        target.value = packageName
    }

    /** 标成（或取消）"我信任"。只影响提醒，提示照常列在这里。 */
    fun setTrusted(rule: RuleId, trusted: Boolean) {
        val name = target.value ?: return
        viewModelScope.launch { repository.setTrusted(name, rule, trusted) }
    }

    /** 读"声明的服务和开机自启接收器"。读过了、正在读，就不再读。 */
    fun loadComponents() {
        val name = target.value ?: return
        if (components.value?.first == name) return
        components.value = name to ComponentsUi.Loading
        viewModelScope.launch {
            val result = when (val reading = repository.components(name)) {
                is Reading.Ok -> ComponentsUi.Loaded(reading.value)
                is Reading.Unavailable -> ComponentsUi.Unreadable(reading.reason)
            }
            // 读的时候用户可能已经换去看别的 App 了: 那边如果已经开始读自己的，就不覆盖它。
            if (components.value?.first == name) components.value = name to result
        }
    }

    private fun finding(stored: StoredFinding) = FindingUi(
        rule = stored.finding.rule,
        severity = stored.finding.severity,
        downgraded = stored.finding.downgraded,
        evidence = stored.finding.evidence,
        firstSeen = stored.firstSeen,
        trusted = stored.trusted,
    )

    companion object {
        const val STOP_AFTER_MS: Long = 5_000

        /** 没信任的在前；严重的在前；再按规则编号。 */
        private val FINDING_ORDER: Comparator<StoredFinding> =
            compareBy<StoredFinding> { it.trusted }.thenByDescending { it.finding.severity }.thenBy { it.finding.rule }

        fun factory(repository: MonitorRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { AppDetailViewModel(repository) }
        }
    }
}
