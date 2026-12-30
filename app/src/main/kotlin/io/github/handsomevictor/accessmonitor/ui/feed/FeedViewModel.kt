package io.github.handsomevictor.accessmonitor.ui.feed

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.handsomevictor.accessmonitor.Refresher
import io.github.handsomevictor.accessmonitor.core.catalog.PackageCatalog
import io.github.handsomevictor.accessmonitor.core.feed.FeedChange
import io.github.handsomevictor.accessmonitor.core.feed.FeedEntries
import io.github.handsomevictor.accessmonitor.core.feed.FeedEntry
import io.github.handsomevictor.accessmonitor.core.feed.FeedKind
import io.github.handsomevictor.accessmonitor.core.feed.InfoDetail
import io.github.handsomevictor.accessmonitor.core.feed.RecordedChange
import io.github.handsomevictor.accessmonitor.core.feed.SignatureShift
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.data.refresh.Sources
import io.github.handsomevictor.accessmonitor.data.repo.FeedItem
import io.github.handsomevictor.accessmonitor.data.repo.MonitorRepository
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/** 动态页的一行: 哪个 App、发生了什么、什么时候记下的。 */
@Immutable
data class FeedRowUi(
    /** 这一行在列表里的固定编号。 */
    val id: Long,

    /** 访问监控记下这个变化的时间（发现它的那次检查的时间）。 */
    val time: Long,
    val packageName: String,

    /** 显示用的名称。查不到名称时是包名。 */
    val appName: String,
    val versionCode: Long,

    /** 这个 App 现在还装着。 */
    val installed: Boolean,
    val change: FeedChange,

    /** 要标出来的严重程度。只有换了签名的那一种有。 */
    val severity: Severity?,

    /** 这条变化里新的安装来源那个应用（比如应用商店）的名称。不是这种变化、或者查不到名称时是 null。 */
    val installerLabel: String? = null,
)

/** 一天里的变化，新的在前。 */
@Immutable
data class FeedDayUi(
    /** 哪一天（按手机的时区，从 1970-01-01 起的第几天）。 */
    val day: Long,
    val rows: List<FeedRowUi>,
)

/** "只看一个应用"里的一个选项。 */
@Immutable
data class FeedAppUi(val packageName: String, val name: String, val installed: Boolean)

/** 动态页要显示的全部内容。 */
@Immutable
data class FeedUiState(
    /** 数据库的第一批结果还没到。 */
    val loading: Boolean = true,

    /** 至少检查过一次手机上的 App。没检查过时不能说"没有变化"。 */
    val everRefreshed: Boolean = false,

    /** 记录里有变化（筛选之前）。 */
    val hasRecords: Boolean = false,

    /** 筛选之后的变化，按天分组，新的一天在前。 */
    val days: List<FeedDayUi> = emptyList(),

    /** 算这一屏内容时是哪一天，用来写"今天""昨天"。 */
    val today: Long = 0,

    /** 只看这几类。空的是全部。 */
    val kinds: Set<FeedKind> = emptySet(),

    /** 只看这一个 App。null 是全部。 */
    val app: FeedAppUi? = null,

    /** 记录里出现过的 App，按名称排序。 */
    val apps: List<FeedAppUi> = emptyList(),

    /** 记录比一次读的上限多，更早的没有读出来。 */
    val truncated: Boolean = false,

    /** 已装的 App 现在读不到的原因（读不到就发现不了变化）。读得到时是 null。 */
    val unreadable: Reading.Reason? = null,
    val refreshing: Boolean = false,
    val refreshFailed: Boolean = false,
) {
    /** 用户选了筛选条件。 */
    val filtered: Boolean get() = kinds.isNotEmpty() || app != null
}

/**
 * 动态页的状态。
 *
 * 数据来自数据库（先显示缓存）。整理成行、分组、筛选是纯计算，在 [compute] 上做，不占主线程。
 *
 * 一次最多读 [LIMIT] 条: 历史可以有几万条，全读进内存没有必要，列表也滑不到那么远。
 * 只看一个 App 时单独读它自己的 [LIMIT] 条，所以它更早的记录也看得到。
 */
@OptIn(ExperimentalCoroutinesApi::class)
// 整个 App 只有一个，不会被换掉；对外只有不会变的 Flow 和方法。标成稳定，界面拿着它不会因此多重画。
@Stable
class FeedViewModel(
    private val repository: MonitorRepository,
    private val refresher: Refresher,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    compute: CoroutineDispatcher = Dispatchers.Default,
    started: SharingStarted = SharingStarted.WhileSubscribed(STOP_AFTER_MS),
) : ViewModel() {

    private val kinds = MutableStateFlow(emptySet<FeedKind>())
    private val app = MutableStateFlow<String?>(null)

    /** 数据库里的东西。 */
    private data class Stored(
        val recent: List<RecordedChange>,
        val truncated: Boolean,
        val installed: Map<String, AppRecord>,
        val everRefreshed: Boolean,
        val unreadable: Reading.Reason?,
    )

    /** 用户选的筛选条件，以及选中的那个 App 自己的记录（[ownOf] 是这份记录属于哪个 App）。 */
    private data class Chosen(val kinds: Set<FeedKind>, val app: String?, val ownOf: String?, val own: List<RecordedChange>, val ownTruncated: Boolean)

    // 多读一条: 读出来比上限多，才知道还有更早的没显示。
    private val stored = combine(repository.feed(LIMIT + 1), repository.apps, repository.lastRefresh, repository.sources) { items, apps, last, sources ->
        Stored(
            recent = items.take(LIMIT).map(::recorded),
            truncated = items.size > LIMIT,
            installed = apps.associate { it.app.packageName to it.app },
            everRefreshed = last != null,
            unreadable = sources[Sources.PACKAGES]?.unavailable?.reason,
        )
    }

    private val own = app.flatMapLatest { name ->
        if (name == null) flowOf(null) else repository.feedOf(name, LIMIT + 1).map { items -> name to items }
    }

    private val chosen = combine(kinds, app, own) { kinds, app, own ->
        val items = own?.second.orEmpty()
        Chosen(kinds, app, own?.first, items.take(LIMIT).map(::recorded), ownTruncated = items.size > LIMIT)
    }

    val state: StateFlow<FeedUiState> = combine(stored, chosen, refresher.state) { stored, chosen, refresh ->
        // 刚选了一个 App、它自己的记录还没读出来时，先从手头最近的记录里挑出它的，不让列表空一下。
        val ownReady = chosen.app != null && chosen.ownOf == chosen.app
        val source = when {
            chosen.app == null -> stored.recent
            ownReady -> chosen.own
            else -> stored.recent.filter { it.event.packageName == chosen.app }
        }
        // 卸载了的 App 的名称只能从记录里找。
        val known = FeedEntries.records(stored.recent + chosen.own)
        val entries = FeedEntries.of(source)
        val shown = if (chosen.kinds.isEmpty()) entries else entries.filter { it.change.kind in chosen.kinds }
        val zone = zone()
        val apps = choices(stored, known)
        FeedUiState(
            loading = false,
            everRefreshed = stored.everRefreshed,
            hasRecords = stored.recent.isNotEmpty(),
            days = shown.map { feedRow(it, stored.installed, known) }.groupBy { FeedEntries.dayOf(it.time, zone) }.map { (day, rows) -> FeedDayUi(day, rows) },
            today = FeedEntries.dayOf(clock(), zone),
            kinds = chosen.kinds,
            app = chosen.app?.let { name -> apps.firstOrNull { it.packageName == name } ?: appOf(name, stored.installed, known) },
            apps = apps,
            truncated = if (ownReady) chosen.ownTruncated else stored.truncated,
            unreadable = stored.unreadable,
            refreshing = refresh.running,
            refreshFailed = refresh.failed,
        )
    }.flowOn(compute).stateIn(viewModelScope, started, FeedUiState())

    /** 点一类: 没选就选上，选了就取消。可以同时选几类，显示的是它们合起来的。 */
    fun toggleKind(kind: FeedKind) = kinds.update { if (kind in it) it - kind else it + kind }

    /** 只看一个 App。null 是看全部。 */
    fun selectApp(packageName: String?) {
        app.value = packageName
    }

    fun clearFilters() {
        kinds.value = emptySet()
        app.value = null
    }

    fun refresh() = refresher.manual()

    private fun recorded(item: FeedItem) = RecordedChange(item.id, item.time, item.event)

    private fun appOf(packageName: String, installed: Map<String, AppRecord>, known: Map<String, AppRecord>): FeedAppUi {
        val record = installed[packageName] ?: known[packageName]
        return FeedAppUi(packageName, record?.label?.ifBlank { packageName } ?: packageName, installed = packageName in installed)
    }

    /** 最近的记录里出现过的 App。名称按当前语言的习惯排（中文按拼音）；每次重新取，因为用户可能换了系统语言。 */
    private fun choices(stored: Stored, known: Map<String, AppRecord>): List<FeedAppUi> {
        val collator = Collator.getInstance()
        val byName = Comparator<String> { a, b -> collator.compare(a, b) }
        return stored.recent.mapTo(LinkedHashSet()) { it.event.packageName }
            .map { appOf(it, stored.installed, known) }
            .sortedWith(compareBy<FeedAppUi, String>(byName) { it.name }.thenBy { it.packageName })
    }

    companion object {
        /** 一次最多读多少条变化。 */
        const val LIMIT: Int = 500

        /** 页面不显示以后，再等这么久才停止订阅数据库（转屏、切到别的页面马上回来时不用重新查）。 */
        const val STOP_AFTER_MS: Long = 5_000

        fun factory(repository: MonitorRepository, refresher: Refresher): ViewModelProvider.Factory =
            viewModelFactory { initializer { FeedViewModel(repository, refresher) } }
    }
}

/**
 * 把整理好的一条变化配上 App 的名称和图标，成为列表里的一行。动态页和总览页的"最近变化"共用，两处写出来的一样。
 *
 * @param installed 还装着的 App。
 * @param known 记录里出现过的 App（已经卸载的名称只能从这里找）。
 */
internal fun feedRow(entry: FeedEntry, installed: Map<String, AppRecord>, known: Map<String, AppRecord>): FeedRowUi {
    val name = entry.packageName
    val record = installed[name] ?: known[name]
    return FeedRowUi(
        id = entry.id,
        time = entry.time,
        packageName = name,
        appName = record?.label?.ifBlank { name } ?: name,
        versionCode = record?.versionCode ?: 0,
        installed = name in installed,
        change = entry.change,
        severity = severityOf(entry.change, name, record),
        installerLabel = installerOf(entry.change)?.let { installed[it] ?: known[it] }?.label?.takeIf(String::isNotBlank),
    )
}

/** 这条变化里新的安装来源的包名。不是这种变化时是 null。 */
private fun installerOf(change: FeedChange): String? =
    (change as? FeedChange.Info)?.details?.firstNotNullOfOrNull { (it as? InfoDetail.Installer)?.packageName }

/**
 * 只有"换了签名"标严重程度，和提示里的那条规则（签名换了）标的一样:
 * 系统核心组件是"信息"，别的是"高"。其他变化只是事实，不标。
 */
private fun severityOf(change: FeedChange, packageName: String, record: AppRecord?): Severity? = when {
    change !is FeedChange.Signature || change.shift != SignatureShift.REPLACED -> null
    PackageCatalog.isCoreComponent(packageName, record?.isSystem == true) -> Severity.INFO
    else -> Severity.HIGH
}
