package io.github.handsomevictor.accessmonitor.ui.detail

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.handsomevictor.accessmonitor.core.capture.AppConnections
import io.github.handsomevictor.accessmonitor.core.capture.CaptureViews
import io.github.handsomevictor.accessmonitor.core.chart.BarCharts
import io.github.handsomevictor.accessmonitor.core.chart.ChartRange
import io.github.handsomevictor.accessmonitor.core.chart.TimeWindow
import io.github.handsomevictor.accessmonitor.core.chart.Timeline
import io.github.handsomevictor.accessmonitor.core.chart.TrafficSplit
import io.github.handsomevictor.accessmonitor.core.detail.DetailNotes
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
import io.github.handsomevictor.accessmonitor.data.repo.CaptureRepository
import io.github.handsomevictor.accessmonitor.data.repo.MonitorRepository
import io.github.handsomevictor.accessmonitor.data.repo.SourceStatus
import io.github.handsomevictor.accessmonitor.data.repo.StoredFinding
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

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

    /** 算这一屏内容时是哪一天（按手机的时区，从 1970-01-01 起的第几天），用来写"今天""昨天"。 */
    val today: Long = 0,

    /** 基本信息。数据库里没有这个 App 时是 null。 */
    val app: AppRecord? = null,

    /** 安装来源那个应用（比如应用商店）的名称。没有安装来源、或者它不在应用列表里时是 null。 */
    val installerLabel: String? = null,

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

    /** 流量和使用情况里有读不到的。这时依赖它们的提示出不来，摘要里要说明。 */
    val usageUnreadable: Boolean = false,

    /** "权限关着，却有访问记录"那条提示点到的操作。权限分区把对应的那一行指到这条提示上。 */
    val deniedAlerted: Set<String> = emptySet(),
    val components: ComponentsUi = ComponentsUi.Idle,

    /** 访问时间线看多长时间，和它的内容。 */
    val timelineRange: ChartRange = AppDetailViewModel.TIMELINE_RANGE,
    val timeline: SectionUi<TimelineUi> = SectionUi.Loading,

    /** 流量看多长时间、按什么分，和它的内容。 */
    val trafficRange: ChartRange = AppDetailViewModel.DAILY_RANGE,
    val trafficSplit: TrafficSplit = TrafficSplit.GROUND,
    val traffic: SectionUi<TrafficUi> = SectionUi.Loading,

    /** 使用时长看多长时间，和它的内容。 */
    val usageRange: ChartRange = AppDetailViewModel.DAILY_RANGE,
    val usage: SectionUi<UsageUi> = SectionUi.Loading,

    /** 连接记录: 这个应用在以前的抓包里连过的域名和地址。没有抓到过它时是空的。 */
    val connections: AppConnections = AppConnections.NONE,
)

/**
 * 详情页的状态。整个 App 只有一个，[show] 决定现在看哪个 App。
 * 调用 [show] 之后、新内容到之前，[state] 里还是上一个 App 的: 用 [AppDetailUiState.packageName] 区分。
 *
 * 数据来自数据库（先显示缓存）。只有"声明的服务和开机自启接收器"是现读的，而且等用户展开"技术信息"才读。
 *
 * 三张图（访问时间线、流量、使用时长）各自查各自的: 把记录整理成图上的标记和柱都在 [compute] 上做，
 * 界面拿到的是算好的、不会再变的结果。它们不拖住页面上半部分: 上半部分的结果先到就先显示。
 */
@OptIn(ExperimentalCoroutinesApi::class)
// 整个 App 只有一个，不会被换掉；对外只有不会变的 Flow 和方法。标成稳定，界面拿着它不会因此多重画。
@Stable
class AppDetailViewModel(
    private val repository: MonitorRepository,
    private val captures: CaptureRepository,
    compute: CoroutineDispatcher = Dispatchers.Default,
    started: SharingStarted = SharingStarted.WhileSubscribed(STOP_AFTER_MS),
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : ViewModel() {

    private val target = MutableStateFlow<String?>(null)

    private val timelineRange = MutableStateFlow(TIMELINE_RANGE)
    private val trafficRange = MutableStateFlow(DAILY_RANGE)
    private val trafficSplit = MutableStateFlow(TrafficSplit.GROUND)
    private val usageRange = MutableStateFlow(DAILY_RANGE)

    /** 三张图上一次算出来的结果。离开页面一会儿再回来时先拿它顶上，不闪一下"正在加载"。 */
    private val timelineCache = SectionCache<TimelineUi>()
    private val trafficCache = SectionCache<TrafficUi>()
    private val usageCache = SectionCache<UsageUi>()

    /** 现读的组件，记着是哪个 App 的: 换了 App 以后旧的结果不能显示出来。 */
    private val components = MutableStateFlow<Pair<String, ComponentsUi>?>(null)

    val state: StateFlow<AppDetailUiState> = target.flatMapLatest { name ->
        if (name == null) {
            flowOf(AppDetailUiState())
        } else {
            combine(basics(name), charts(name), connections(name)) { basics, charts, connections ->
                basics.copy(
                    connections = connections,
                    timelineRange = charts.timelineRange,
                    timeline = charts.timeline,
                    trafficRange = charts.trafficRange,
                    trafficSplit = charts.trafficSplit,
                    traffic = charts.traffic,
                    usageRange = charts.usageRange,
                    usage = charts.usage,
                )
            }
        }
    }.flowOn(compute).stateIn(viewModelScope, started, AppDetailUiState())

    /** 页面上半部分: 头部、摘要、提示、权限、应用信息、技术信息。 */
    private fun basics(name: String): Flow<AppDetailUiState> = combine(
        repository.app(name),
        repository.ops(name),
        repository.findingsOf(name),
        repository.sources,
        combine(components, installerLabel(name), ::Pair),
    ) { detail, ops, findings, sources, (loaded, installerLabel) ->
        val sections = PermissionSections.build(detail?.permissions.orEmpty(), ops, detail?.deniedSince.orEmpty())
        val special = detail?.specialAccess.orEmpty().sorted()
        AppDetailUiState(
            packageName = name,
            loading = false,
            today = Instant.ofEpochMilli(clock()).atZone(zone()).toLocalDate().toEpochDay(),
            app = detail?.app,
            installerLabel = installerLabel,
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
            usageUnreadable = sources[Sources.NET]?.unavailable != null || sources[Sources.USAGE]?.unavailable != null,
            deniedAlerted = DetailNotes.deniedAccessAlerted(findings.map { it.finding }),
            components = loaded?.takeIf { it.first == name }?.second ?: ComponentsUi.Idle,
        )
        // 这里不先发一个"加载中": 离开页面一会儿再回来时会重新订阅，那样页面会闪一下，展开的地方和滚动位置都丢掉。
        // 换 App 时手里还是上一个 App 的内容，由页面按 packageName 判断（见 AppDetailPage）。
    }

    /**
     * 安装来源那个应用的名称，从已经存着的应用列表里找（不为它另外问系统）。
     * 找不到（商店已经卸载，或者它不在列表里）时是 null，页面上写包名。
     */
    private fun installerLabel(name: String): Flow<String?> =
        repository.app(name).map { it?.app?.installer }.distinctUntilChanged().flatMapLatest { installer ->
            if (installer == null) {
                flowOf(null)
            } else {
                repository.apps.map { apps -> apps.firstOrNull { it.app.packageName == installer }?.app?.label?.takeIf(String::isNotBlank) }
            }
        }.distinctUntilChanged()

    /** 连接记录: 这个应用在所有抓包里连过的地方，合并去重。整理是纯计算，和别的一样在 compute 上做。 */
    private fun connections(name: String): Flow<AppConnections> =
        combine(captures.flowsOf(name), captures.sessions) { flows, sessions -> CaptureViews.connectionsOf(name, flows, sessions) }
            .distinctUntilChanged()

    private data class Charts(
        val timelineRange: ChartRange,
        val timeline: SectionUi<TimelineUi>,
        val trafficRange: ChartRange,
        val trafficSplit: TrafficSplit,
        val traffic: SectionUi<TrafficUi>,
        val usageRange: ChartRange,
        val usage: SectionUi<UsageUi>,
    )

    /**
     * 三张图。选的范围单独传: 点了范围以后按钮马上换过去，图等新的结果到了再换（中间不清空，页面不会跳）。
     */
    private fun charts(name: String): Flow<Charts> {
        val sections = combine(
            timeline(name).cached(name, timelineCache),
            traffic(name).cached(name, trafficCache),
            usage(name).cached(name, usageCache),
        ) { timeline, traffic, usage -> Triple(timeline, traffic, usage) }
        return combine(sections, timelineRange, trafficRange, trafficSplit, usageRange) { (timeline, traffic, usage), timelineRange, trafficRange, split, usageRange ->
            Charts(timelineRange, timeline, trafficRange, split, traffic, usageRange, usage)
        }
    }

    /** 访问时间线: 从现在往前数选中的那么长。 */
    private fun timeline(name: String): Flow<SectionUi<TimelineUi>> = timelineRange.flatMapLatest { range ->
        // 查的时候多往前查一点没关系（多出来的落在范围外面，不画）；"现在"每次有新结果时重新取，新记下的访问才落得进来。
        combine(repository.timeline(name, clock() - range.span), repository.sources) { events, sources ->
            val reason = unreadable(sources, Sources.APP_OPS)
            if (reason != null) return@combine SectionUi.Unreadable(reason)
            val end = clock() + 1
            val window = TimeWindow(end - range.span, end)
            SectionUi.Ready(
                TimelineUi(
                    data = Timeline.build(events, window),
                    recordedSince = sources[Sources.APP_OPS]?.okSince?.takeIf { it > window.start },
                ),
            )
        }
    }

    /**
     * 流量: 含今天在内选中的那么多天，按 UTC 的天（流量就是这么存的）。
     *
     * 流量是按 UID 记的。几个应用共用一个 UID 时分不开，这里是它们的合计，[TrafficUi.others] 说还有几个。
     */
    private fun traffic(name: String): Flow<SectionUi<TrafficUi>> = combine(
        repository.app(name).map { it?.app?.uid }.distinctUntilChanged(),
        trafficRange,
        trafficSplit,
    ) { uid, range, split -> Triple(uid, range, split) }.flatMapLatest { (uid, range, split) ->
        if (uid == null) return@flatMapLatest flowOf(SectionUi.Loading)
        val since = BarCharts.trafficSince(clock(), range.days)
        combine(repository.traffic(uid, since), repository.trafficRecordedSince, repository.sources, repository.apps) { usage, recordedSince, sources, apps ->
            val reason = unreadable(sources, Sources.NET)
            if (reason != null) return@combine SectionUi.Unreadable(reason)
            val now = clock().coerceAtLeast(since)
            val chart = BarCharts.traffic(usage, since, now, split, recordedSince)
            val ground = if (split == TrafficSplit.GROUND) chart else BarCharts.traffic(usage, since, now, TrafficSplit.GROUND, recordedSince)
            SectionUi.Ready(
                TrafficUi(
                    chart = chart,
                    background = ground.totals[0],
                    foreground = ground.totals[1],
                    others = apps.count { it.app.uid == uid && it.app.packageName != name },
                    recordedSince = recordedSince?.takeIf { it > since },
                    dayBoundary = since.takeIf { zone().rules.getOffset(Instant.ofEpochMilli(now)) != ZoneOffset.UTC },
                ),
            )
        }
    }

    /** 使用时长: 含今天在内选中的那么多天，按手机时区的天。 */
    private fun usage(name: String): Flow<SectionUi<UsageUi>> = usageRange.flatMapLatest { range ->
        val zone = zone()
        val since = BarCharts.usageSince(clock(), range.days, zone)
        combine(repository.usage(name, since), repository.usageRecordedSince, repository.sources) { days, recordedSince, sources ->
            val reason = unreadable(sources, Sources.USAGE)
            if (reason != null) return@combine SectionUi.Unreadable(reason)
            val now = clock().coerceAtLeast(since)
            SectionUi.Ready(
                UsageUi(
                    chart = BarCharts.usage(days, since, now, zone, recordedSince),
                    totals = BarCharts.usageTotals(days, since, now, zone),
                    recordedSince = recordedSince?.takeIf { it > since },
                ),
            )
        }
    }

    /**
     * 一个数据源现在读不到的原因。读得到时是 null。
     *
     * 一条读取情况都没有也按"读不到"算: 不知道读没读到时，不能把空的图说成"没有"。
     */
    private fun unreadable(sources: Map<String, SourceStatus>, source: String): Reading.Reason? {
        val status = sources[source] ?: return Reading.Reason.FAILED
        return status.unavailable?.reason
    }

    /** 一张图上一次的结果，记着是哪个 App 的。 */
    private class SectionCache<T> {
        @Volatile
        var entry: Pair<String, SectionUi<T>>? = null
    }

    /**
     * 开始订阅时先发上一次的结果（同一个 App 的才算），没有就先发"正在加载"。
     * 换范围不经过这里，所以换范围时不会闪一下"正在加载"。
     */
    private fun <T> Flow<SectionUi<T>>.cached(name: String, cache: SectionCache<T>): Flow<SectionUi<T>> =
        onEach { cache.entry = name to it }
            .onStart { emit(cache.entry?.takeIf { it.first == name }?.second ?: SectionUi.Loading) }

    /** 访问时间线看多长时间。 */
    fun setTimelineRange(range: ChartRange) {
        timelineRange.value = range
    }

    /** 流量看多长时间。 */
    fun setTrafficRange(range: ChartRange) {
        trafficRange.value = range
    }

    /** 流量按前台后台分，还是按网络分。 */
    fun setTrafficSplit(split: TrafficSplit) {
        trafficSplit.value = split
    }

    /** 使用时长看多长时间。 */
    fun setUsageRange(range: ChartRange) {
        usageRange.value = range
    }

    /** 看这个 App。 */
    fun show(packageName: String) {
        // 换去看另一个 App 时，几张图的范围回到默认: 上一个 App 那里选的不带过来。
        if (target.value != packageName) {
            timelineRange.value = TIMELINE_RANGE
            trafficRange.value = DAILY_RANGE
            trafficSplit.value = TrafficSplit.GROUND
            usageRange.value = DAILY_RANGE
        }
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

        /** 访问时间线默认看 7 天。 */
        val TIMELINE_RANGE: ChartRange = ChartRange.WEEK

        /** 流量和使用时长默认也看 7 天: 三张图一打开看的是同一段时间，上下对得上。 */
        val DAILY_RANGE: ChartRange = ChartRange.WEEK

        /** 没信任的在前；严重的在前；再按规则编号。 */
        private val FINDING_ORDER: Comparator<StoredFinding> =
            compareBy<StoredFinding> { it.trusted }.thenByDescending { it.finding.severity }.thenBy { it.finding.rule }

        fun factory(repository: MonitorRepository, captures: CaptureRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { AppDetailViewModel(repository, captures) }
        }
    }
}
