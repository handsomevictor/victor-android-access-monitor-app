package io.github.handsomevictor.accessmonitor.ui.apps

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.handsomevictor.accessmonitor.GrantMonitor
import io.github.handsomevictor.accessmonitor.Refresher
import io.github.handsomevictor.accessmonitor.core.list.AppFilter
import io.github.handsomevictor.accessmonitor.core.list.AppKind
import io.github.handsomevictor.accessmonitor.core.list.AppList
import io.github.handsomevictor.accessmonitor.core.list.AppListItem
import io.github.handsomevictor.accessmonitor.core.list.AppSort
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.data.refresh.Sources
import io.github.handsomevictor.accessmonitor.data.repo.MonitorRepository
import io.github.handsomevictor.accessmonitor.data.repo.SourceStatus
import io.github.handsomevictor.accessmonitor.ui.onboarding.MissingGrants
import java.text.Collator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/** 列表里显示的一行。 */
@Immutable
data class AppRowUi(
    val packageName: String,
    val name: String,
    val versionCode: Long,

    /** 要提示的提示里最高的严重程度。没有提示时是 null。 */
    val severity: Severity?,

    /** 它拿到了哪几类数据的权限，按类别的固定顺序。 */
    val granted: List<DataCategory>,
    val backgroundBytes: Long?,
    val sharedUid: Boolean,
    val latestAccess: Long?,
    val firstInstall: Long,
)

/** 哪一种数据读不到。 */
enum class UnreadableKind { APPS, ACCESS, TRAFFIC }

/** 一种数据现在读不到，以及原因。 */
@Immutable
data class UnreadableUi(val kind: UnreadableKind, val reason: Reading.Reason)

/** 应用页要显示的全部内容。 */
@Immutable
data class AppsUiState(
    /** 数据库的第一批结果还没到。 */
    val loading: Boolean = true,

    /** 一共记录了多少个 App（筛选之前）。 */
    val total: Int = 0,
    val rows: List<AppRowUi> = emptyList(),
    val filter: AppFilter = AppFilter(),
    val sort: AppSort = AppSort.SEVERITY,

    /** 现在读不到的数据。读不到要说出来，不能显示成"没有"。 */
    val unreadable: List<UnreadableUi> = emptyList(),

    /** 要不要显示"授权缺失"的横幅，缺的是哪几项。不缺、还不知道、或者用户关掉了横幅，都是 null。 */
    val missingGrants: MissingGrants? = null,
    val refreshing: Boolean = false,
    val refreshFailed: Boolean = false,

    /** 上一次读到已装的 App 是什么时候。从来没有读到过时是 null。读不到时用它说明现在显示的是哪一次的结果。 */
    val appsLastOk: Long? = null,

    /** 算这一屏内容时的时间，用来显示"多久以前"。 */
    val now: Long = 0,
)

/**
 * 应用页的状态。
 *
 * 数据来自数据库（先显示缓存）；筛选和排序是 `:core` 里的纯计算，在 [compute] 上做，不占主线程。
 */
// 整个 App 只有一个，不会被换掉；对外只有不会变的 Flow 和方法。标成稳定，界面拿着它不会因此多重画。
@Stable
class AppsViewModel(
    private val repository: MonitorRepository,
    private val refresher: Refresher,
    private val grants: GrantMonitor,
    private val clock: () -> Long = System::currentTimeMillis,
    compute: CoroutineDispatcher = Dispatchers.Default,
    started: SharingStarted = SharingStarted.WhileSubscribed(STOP_AFTER_MS),
) : ViewModel() {

    private val filter = MutableStateFlow(AppFilter())
    private val sort = MutableStateFlow(AppSort.SEVERITY)

    /**
     * 搜索框里的文字。输入框要立刻显示刚打的字，所以它单独放在这里，不等筛选算完。
     */
    var query: String by mutableStateOf("")
        private set

    /** 横幅: 缺授权、并且用户这次没把它关掉。 */
    private val banner = combine(grants.state, grants.bannerDismissed) { current, dismissed ->
        if (dismissed) null else MissingGrants.of(current)
    }

    val state: StateFlow<AppsUiState> = combine(
        repository.appList(),
        repository.sources,
        filter,
        sort,
        refresher.state,
    ) { items, sources, filter, sort, refresh ->
        val now = clock()
        val shown = AppList.apply(items, filter, sort, now - AppList.RECENT_ACCESS_WINDOW_MS, names = nameOrder())
        AppsUiState(
            loading = false,
            total = items.size,
            rows = shown.map(::row),
            filter = filter,
            sort = sort,
            unreadable = unreadable(sources),
            refreshing = refresh.running,
            refreshFailed = refresh.failed,
            appsLastOk = sources[Sources.PACKAGES]?.lastOk,
            now = now,
        )
    }.combine(banner) { content, missing -> content.copy(missingGrants = missing) }
        .flowOn(compute).stateIn(viewModelScope, started, AppsUiState())

    fun dismissBanner() = grants.dismissBanner()

    fun onQuery(text: String) {
        query = text
        filter.update { it.copy(query = text) }
    }

    fun toggleKind(kind: AppKind) = filter.update { it.copy(kinds = it.kinds.toggle(kind)) }

    fun toggleWithFindings() = filter.update { it.copy(withFindings = !it.withFindings) }

    fun toggleNoLauncher() = filter.update { it.copy(noLauncher = !it.noLauncher) }

    fun toggleGranted(category: DataCategory) = filter.update { it.copy(granted = it.granted.toggle(category)) }

    fun toggleAccessed(category: DataCategory) = filter.update { it.copy(accessed = it.accessed.toggle(category)) }

    /**
     * 只看最近访问过 [category] 这一类数据的 App，别的筛选和搜索都清掉。
     * 总览页点一类敏感数据时用: 那里数出来几个 App，这里就正好列出那几个。
     */
    fun showAccessed(category: DataCategory) {
        query = ""
        filter.value = AppFilter(accessed = setOf(category))
    }

    /** 清掉全部筛选和搜索。 */
    fun clearFilters() {
        query = ""
        filter.value = AppFilter()
    }

    fun sortBy(order: AppSort) {
        sort.value = order
    }

    fun refresh() = refresher.manual()

    private fun row(item: AppListItem) = AppRowUi(
        packageName = item.packageName,
        name = item.displayName,
        versionCode = item.versionCode,
        severity = item.findings.highest,
        granted = item.granted.sorted(),
        backgroundBytes = item.backgroundBytes,
        sharedUid = item.sharedUid,
        latestAccess = item.latestAccess,
        firstInstall = item.firstInstall,
    )

    private fun unreadable(sources: Map<String, SourceStatus>): List<UnreadableUi> = buildList {
        for ((source, kind) in WATCHED_SOURCES) {
            val reason = sources[source]?.unavailable?.reason ?: continue
            add(UnreadableUi(kind, reason))
        }
    }

    /** 名称按当前语言的习惯排（中文按拼音）。每次重新取，因为用户可能换了系统语言。 */
    private fun nameOrder(): Comparator<String> {
        val collator = Collator.getInstance()
        return Comparator { a, b -> collator.compare(a, b) }
    }

    private fun <T> Set<T>.toggle(item: T): Set<T> = if (item in this) this - item else this + item

    companion object {
        /** 页面不显示以后，再等这么久才停止订阅数据库（转屏、切到别的页面马上回来时不用重新查）。 */
        const val STOP_AFTER_MS: Long = 5_000

        /** 这个页面用到的数据源，按显示的顺序。 */
        private val WATCHED_SOURCES = listOf(
            Sources.PACKAGES to UnreadableKind.APPS,
            Sources.APP_OPS to UnreadableKind.ACCESS,
            Sources.NET to UnreadableKind.TRAFFIC,
        )

        fun factory(repository: MonitorRepository, refresher: Refresher, grants: GrantMonitor): ViewModelProvider.Factory =
            viewModelFactory { initializer { AppsViewModel(repository, refresher, grants) } }
    }
}
