package io.github.handsomevictor.accessmonitor.ui.overview

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.handsomevictor.accessmonitor.GrantMonitor
import io.github.handsomevictor.accessmonitor.Refresher
import io.github.handsomevictor.accessmonitor.core.feed.FeedEntries
import io.github.handsomevictor.accessmonitor.core.feed.RecordedChange
import io.github.handsomevictor.accessmonitor.core.list.AppList
import io.github.handsomevictor.accessmonitor.core.list.AppListItem
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.overview.AlertEntry
import io.github.handsomevictor.accessmonitor.core.overview.Overview
import io.github.handsomevictor.accessmonitor.core.overview.TrafficRange
import io.github.handsomevictor.accessmonitor.core.overview.UidTraffic
import io.github.handsomevictor.accessmonitor.core.rules.Trust
import io.github.handsomevictor.accessmonitor.data.refresh.Sources
import io.github.handsomevictor.accessmonitor.data.repo.MonitorRepository
import io.github.handsomevictor.accessmonitor.data.repo.SourceStatus
import io.github.handsomevictor.accessmonitor.data.repo.StoredFinding
import io.github.handsomevictor.accessmonitor.ui.feed.FeedRowUi
import io.github.handsomevictor.accessmonitor.ui.feed.feedRow
import io.github.handsomevictor.accessmonitor.ui.onboarding.MissingGrants
import java.text.Collator
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/** "需要关注"里的一行: 哪个 App 的哪条提示。 */
@Immutable
data class AlertRowUi(
    val packageName: String,
    val appName: String,
    val versionCode: Long,
    val rule: RuleId,
    val severity: Severity,
)

/** "敏感访问"里的一行: 一类数据最近被几个 App 访问过。 */
@Immutable
data class AccessRowUi(val category: DataCategory, val apps: Int)

/** "后台流量前几名"里的一行。 */
@Immutable
data class TrafficRowUi(
    val packageName: String,
    val appName: String,
    val versionCode: Long,

    /** 另外还有几个 App 的流量和它记在一起（系统不分开记）。 */
    val others: Int,
    val background: Long,

    /** 后台占它全部流量的百分之几。只写成字。 */
    val percent: Int,

    /** 横条画多长，0 到 1: 它的后台流量 ÷ 第一名的后台流量。 */
    val bar: Float,
)

/** "最近变化"里的一行，以及它是哪一天记下的（按手机的时区，从 1970-01-01 起的第几天）。 */
@Immutable
data class ChangeRowUi(val row: FeedRowUi, val day: Long)

/** 总览页要显示的全部内容。 */
@Immutable
data class OverviewUiState(
    /** 数据库的第一批结果还没到。 */
    val loading: Boolean = true,

    /** 至少检查过一次手机上的 App。没检查过时四张卡片都不能下结论。 */
    val everRefreshed: Boolean = false,

    /** 上一次检查的时间。 */
    val lastRefresh: Long? = null,

    /** 上一次检查是哪一天（和 [today] 同一种算法）。 */
    val lastRefreshDay: Long = 0,

    /** 算这一屏内容时是哪一天，用来写"今天""昨天"。 */
    val today: Long = 0,

    /** 监控着多少个 App。 */
    val appCount: Int = 0,

    /** 读数据要用的授权里现在缺哪几项。不缺或者还不知道时是 null。 */
    val missingGrants: MissingGrants? = null,

    /** 已装的 App 现在读不到的原因。读得到时是 null。 */
    val appsUnreadable: Reading.Reason? = null,

    /** 上一次读到已装的 App 是什么时候。从来没有读到过时是 null。读不到时用它说明现在显示的是哪一次的结果。 */
    val appsLastOk: Long? = null,

    /** 要显示的那几条需要关注的提示: 只有高和中（没展开时最多 `Overview.ALERT_LIMIT` 条）。 */
    val alerts: List<AlertRowUi> = emptyList(),

    /** 需要关注的提示一共有几条。 */
    val alertCount: Int = 0,
    val alertsExpanded: Boolean = false,

    /** 知道就行的提示（低和信息），全部。默认收着，[notedExpanded] 时才列出来。 */
    val noted: List<AlertRowUi> = emptyList(),
    val notedExpanded: Boolean = false,

    /** 访问记录现在读不到的原因。读不到时 [access] 是空的: 不拿旧数据当成"最近 24 小时"。 */
    val accessUnreadable: Reading.Reason? = null,
    val access: List<AccessRowUi> = emptyList(),

    /** 流量现在读不到的原因。读不到时 [traffic] 是空的。 */
    val trafficUnreadable: Reading.Reason? = null,
    val range: TrafficRange = DEFAULT_RANGE,
    val traffic: List<TrafficRowUi> = emptyList(),

    /** [traffic] 是从什么时候算起的。 */
    val trafficSince: Long = 0,

    /** 流量的记录比 [trafficSince] 开始得晚时，是从什么时候开始的。记录盖得住整个范围时是 null。 */
    val trafficRecordedSince: Long? = null,
    val changes: List<ChangeRowUi> = emptyList(),
    val refreshing: Boolean = false,
    val refreshFailed: Boolean = false,
) {
    /** 有的数据读不到，所以依赖它们的提示不会出现。这时"没有需要关注的事"要带上这句话。 */
    val alertsPartial: Boolean get() = accessUnreadable != null || trafficUnreadable != null

    companion object {
        /** 一打开选哪个范围: 7 天，和应用列表里写的后台流量是同一个数。 */
        val DEFAULT_RANGE: TrafficRange = TrafficRange.WEEK
    }
}

/**
 * 总览页的状态。
 *
 * 数据来自数据库（先显示缓存）。四张卡片的整理是 `:core` 里的纯计算，在 [compute] 上做，不占主线程。
 * 这里不读系统、不定时、不轮询: 数据库变了才重算。
 */
@OptIn(ExperimentalCoroutinesApi::class)
// 整个 App 只有一个，不会被换掉；对外只有不会变的 Flow 和方法。标成稳定，界面拿着它不会因此多重画。
@Stable
class OverviewViewModel(
    private val repository: MonitorRepository,
    private val refresher: Refresher,
    grants: GrantMonitor,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    compute: CoroutineDispatcher = Dispatchers.Default,
    started: SharingStarted = SharingStarted.WhileSubscribed(STOP_AFTER_MS),
) : ViewModel() {

    private val range = MutableStateFlow(OverviewUiState.DEFAULT_RANGE)
    private val expanded = MutableStateFlow(false)
    private val notedExpanded = MutableStateFlow(false)

    /** 数据库里的东西（流量和变化记录另外读）。 */
    private data class Stored(
        val items: List<AppListItem>,
        val installed: Map<String, AppRecord>,
        val findings: List<StoredFinding>,
        val sources: Map<String, SourceStatus>,
        val lastRefresh: Long?,
    )

    /** 选中的范围里的流量。[since] 是这个范围从什么时候算起，[recordedSince] 是存档从什么时候开始有。 */
    private data class Traffic(val range: TrafficRange, val since: Long, val rows: List<UidTraffic>, val recordedSince: Long?)

    /** 用户在页面上选的，加上页面外面来的状态。 */
    private data class Controls(
        val expanded: Boolean,
        val notedExpanded: Boolean,
        val refreshing: Boolean,
        val refreshFailed: Boolean,
        val missing: MissingGrants?,
    )

    private val stored = combine(
        repository.appList(),
        repository.apps,
        repository.findings,
        repository.sources,
        repository.lastRefresh,
    ) { items, apps, findings, sources, last ->
        Stored(items, apps.associate { it.app.packageName to it.app }, findings, sources, last)
    }

    // 换范围时旧的那一份先留在屏幕上，新的查出来了再换，中间不空一下。
    private val traffic = range.flatMapLatest { chosen ->
        val since = Overview.trafficSince(clock(), chosen)
        combine(repository.trafficByUid(since), repository.trafficRecordedSince) { rows, recordedSince ->
            Traffic(chosen, since, rows, recordedSince)
        }
    }

    private val recent = repository.feed(FEED_ROWS).map { items -> items.map { RecordedChange(it.id, it.time, it.event) } }

    private val controls = combine(expanded, notedExpanded, refresher.state, grants.state) { expanded, noted, refresh, current ->
        Controls(expanded, noted, refresh.running, refresh.failed, MissingGrants.of(current))
    }

    val state: StateFlow<OverviewUiState> = combine(stored, traffic, recent, controls) { stored, traffic, recent, controls ->
        val now = clock()
        val zone = zone()
        val names = nameOrder()
        val accessUnreadable = unreadable(stored.sources, Sources.APP_OPS)
        val trafficUnreadable = unreadable(stored.sources, Sources.NET)
        val trusted = stored.findings.filter { it.trusted }.mapTo(HashSet()) { Trust(it.finding.packageName, it.finding.rule) }
        val alerts = Overview.groups(Overview.alerts(stored.findings.map { it.finding }, trusted, stored.items, names)) { it.finding.severity }
        val packages = stored.sources[Sources.PACKAGES]
        val known = FeedEntries.records(recent)
        OverviewUiState(
            loading = false,
            everRefreshed = stored.lastRefresh != null,
            lastRefresh = stored.lastRefresh,
            lastRefreshDay = stored.lastRefresh?.let { FeedEntries.dayOf(it, zone) } ?: 0,
            today = FeedEntries.dayOf(now, zone),
            appCount = stored.items.size,
            missingGrants = controls.missing,
            appsUnreadable = packages?.unavailable?.reason,
            appsLastOk = packages?.lastOk,
            alerts = Overview.visible(alerts.attention, controls.expanded).map(::alertRow),
            alertCount = alerts.attention.size,
            alertsExpanded = controls.expanded,
            noted = alerts.noted.map(::alertRow),
            notedExpanded = controls.notedExpanded,
            accessUnreadable = accessUnreadable,
            access = if (accessUnreadable != null) {
                emptyList()
            } else {
                Overview.accessCounts(stored.items, now - AppList.RECENT_ACCESS_WINDOW_MS).map { AccessRowUi(it.category, it.apps) }
            },
            trafficUnreadable = trafficUnreadable,
            range = traffic.range,
            traffic = if (trafficUnreadable != null) {
                emptyList()
            } else {
                Overview.topTraffic(traffic.rows, stored.items, names).map { entry ->
                    TrafficRowUi(entry.app.packageName, entry.app.displayName, entry.app.versionCode, entry.others, entry.background, entry.percent, entry.bar)
                }
            },
            trafficSince = traffic.since,
            trafficRecordedSince = traffic.recordedSince?.takeIf { it > traffic.since },
            changes = Overview.recentChanges(recent).map { entry ->
                ChangeRowUi(feedRow(entry, stored.installed, known), FeedEntries.dayOf(entry.time, zone))
            },
            refreshing = controls.refreshing,
            refreshFailed = controls.refreshFailed,
        )
    }.flowOn(compute).stateIn(viewModelScope, started, OverviewUiState())

    /** 流量卡片换一个时间范围。 */
    fun selectRange(chosen: TrafficRange) {
        range.value = chosen
    }

    /** "需要关注"展开看全部，或者收回去。 */
    fun toggleAlerts() = expanded.update { !it }

    /** "其他（知道就行）"那一组展开或者收回去。 */
    fun toggleNoted() = notedExpanded.update { !it }

    private fun alertRow(entry: AlertEntry): AlertRowUi =
        AlertRowUi(entry.app.packageName, entry.app.displayName, entry.app.versionCode, entry.finding.rule, entry.finding.severity)

    fun refresh() = refresher.manual()

    /**
     * 一个数据源现在读不到的原因。读得到时是 null。
     *
     * 检查过以后每个数据源都有一条读取情况。一条都没有也按"读不到"算: 不知道读没读到时，不能说成"没有"。
     */
    private fun unreadable(sources: Map<String, SourceStatus>, source: String): Reading.Reason? {
        val status = sources[source] ?: return Reading.Reason.FAILED
        return status.unavailable?.reason
    }

    /** 名称按当前语言的习惯排（中文按拼音）。每次重新取，因为用户可能换了系统语言。 */
    private fun nameOrder(): Comparator<String> {
        val collator = Collator.getInstance()
        return Comparator { a, b -> collator.compare(a, b) }
    }

    companion object {
        /** 页面不显示以后，再等这么久才停止订阅数据库（转屏、切到别的页面马上回来时不用重新查）。 */
        const val STOP_AFTER_MS: Long = 5_000

        /**
         * 为了凑出几条"最近变化"读多少条记录。一个 App 更新一次可能一下记几十项权限，它们合成一行，
         * 所以要比显示的条数多读很多。
         */
        const val FEED_ROWS: Int = 200

        fun factory(repository: MonitorRepository, refresher: Refresher, grants: GrantMonitor): ViewModelProvider.Factory =
            viewModelFactory { initializer { OverviewViewModel(repository, refresher, grants) } }
    }
}
