package io.github.handsomevictor.accessmonitor.ui.apps

import android.content.res.Resources
import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.catalog.PermissionCatalog
import io.github.handsomevictor.accessmonitor.core.format.ByteFormat
import io.github.handsomevictor.accessmonitor.core.list.AppFilter
import io.github.handsomevictor.accessmonitor.core.list.AppKind
import io.github.handsomevictor.accessmonitor.core.list.AppSort
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.components.AppsUnreadNotice
import io.github.handsomevictor.accessmonitor.ui.components.EmptyState
import io.github.handsomevictor.accessmonitor.ui.components.ErrorLine
import io.github.handsomevictor.accessmonitor.ui.components.GroupPosition
import io.github.handsomevictor.accessmonitor.ui.components.ListRow
import io.github.handsomevictor.accessmonitor.ui.components.PageScaffold
import io.github.handsomevictor.accessmonitor.ui.components.RowIconSize
import io.github.handsomevictor.accessmonitor.ui.components.SectionTitle
import io.github.handsomevictor.accessmonitor.ui.components.SeverityBadge
import io.github.handsomevictor.accessmonitor.ui.components.SkeletonList
import io.github.handsomevictor.accessmonitor.ui.components.UnreadableNote
import io.github.handsomevictor.accessmonitor.ui.components.WhenText
import io.github.handsomevictor.accessmonitor.ui.components.isLargeText
import io.github.handsomevictor.accessmonitor.ui.components.pageWidth
import io.github.handsomevictor.accessmonitor.ui.components.scaledIconSize
import io.github.handsomevictor.accessmonitor.ui.icons.AppIconImage
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons
import io.github.handsomevictor.accessmonitor.ui.onboarding.GrantBanner
import io.github.handsomevictor.accessmonitor.ui.onboarding.MissingGrants
import io.github.handsomevictor.accessmonitor.ui.onboarding.OnboardingStep
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import java.text.DateFormat
import java.util.Date

/** 应用页上用户能做的事。 */
@Stable
class AppsActions(
    val onQuery: (String) -> Unit = {},
    val onToggleKind: (AppKind) -> Unit = {},
    val onToggleWithFindings: () -> Unit = {},
    val onToggleNoLauncher: () -> Unit = {},
    val onToggleGranted: (DataCategory) -> Unit = {},
    val onToggleAccessed: (DataCategory) -> Unit = {},
    val onClearFilters: () -> Unit = {},
    val onSort: (AppSort) -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onOpenApp: (String) -> Unit = {},
    val onSetUpGrant: (OnboardingStep) -> Unit = {},
    val onDismissBanner: () -> Unit = {},
)

/**
 * 应用页: 标题、搜索框和筛选标签固定在上面（不随列表滚动），下面是列表。排序在右上角的菜单里。可以下拉刷新。
 *
 * @param query 搜索框里的文字（立刻更新的那一份）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppsScreen(state: AppsUiState, query: String, actions: AppsActions) {
    PageScaffold(
        title = stringResource(R.string.tab_apps),
        pinned = true,
        actions = { SortMenu(current = state.sort, onSort = actions.onSort) },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            SearchField(query = query, onQuery = actions.onQuery)
            FilterChips(filter = state.filter, actions = actions)
            PullToRefreshBox(
                isRefreshing = state.refreshing,
                onRefresh = actions.onRefresh,
                modifier = Modifier.fillMaxSize(),
            ) {
                when {
                    // 第一次打开、数据库还是空的、正在读: 这时才看得到骨架屏。
                    state.loading || (state.total == 0 && state.refreshing) -> SkeletonList(modifier = Modifier.padding(top = Spacing.s))
                    else -> AppList(state = state, actions = actions)
                }
            }
        }
    }
}

@Composable
private fun AppList(state: AppsUiState, actions: AppsActions) {
    val listState = rememberLazyListState()
    // 换了筛选或排序以后回到最上面。转屏后恢复时条件没变，所以不动。
    val signature = state.filter.hashCode() * 31 + state.sort.ordinal
    var shown by rememberSaveable { mutableIntStateOf(signature) }
    LaunchedEffect(signature) {
        if (shown != signature) {
            shown = signature
            listState.scrollToItem(0)
        }
    }
    val missing = state.missingGrants
    val accessReadable = state.unreadable.none { it.kind == UnreadableKind.ACCESS }
    // 横幅已经说了"没授权所以读不到"的那几项，下面不再重复写一遍。横幅关掉以后照常写。
    val notes = remember(state.unreadable, missing) {
        state.unreadable.filterNot { missing != null && it.reason == Reading.Reason.NOT_GRANTED && missing.covers(it.kind) }
    }
    // 列表顶上的那几项（横幅、"读不到"的说明、刷新失败）可能是列表已经在显示以后才出现的。
    // 列表会让原来的第一行留在原地，新出现的就被挤到屏幕上方、看不见。
    // 所以: 用户本来就停在最上面时，跟着回到最上面；已经往下翻了就不动，不打断用户。
    // 这次没读到应用列表时，那一条说明自己带着"重试"，不再另外写一句"刷新失败"。
    val appsUnread = notes.any { it.kind == UnreadableKind.APPS }
    val refreshFailed = state.refreshFailed && !appsUnread
    val headerCount = (if (missing != null) 1 else 0) + notes.size + (if (refreshFailed) 1 else 0)
    val knownHeaders = remember { intArrayOf(headerCount) }
    if (headerCount > knownHeaders[0]) {
        // 这里列表还没按新内容重新排，读到的是变化之前的位置。重排以后就看不出"原来是不是停在最上面"了。
        // "不能再往上滚"就是停在最上面。只是看一眼，不订阅它。
        val wasAtTop = Snapshot.withoutReadObservation { !listState.canScrollBackward }
        if (wasAtTop) SideEffect { listState.requestScrollToItem(0) }
    }
    SideEffect { knownHeaders[0] = headerCount }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag(TestTags.APPS_LIST),
        contentPadding = PaddingValues(top = Spacing.xs, bottom = Spacing.xl),
    ) {
        if (missing != null) {
            item(key = "banner", contentType = "banner") {
                GrantBanner(
                    missing = missing,
                    onSetUp = actions.onSetUpGrant,
                    onDismiss = actions.onDismissBanner,
                    modifier = Modifier.padding(bottom = Spacing.s),
                )
            }
        }
        items(notes, key = { "note:${it.kind}" }, contentType = { "note" }) { item ->
            val kind = item.kind.text
            if (kind == null) {
                val resources = LocalResources.current
                val text = remember(resources) { WhenText(resources) }
                val lastOk = state.appsLastOk
                AppsUnreadNotice(
                    lastOk = remember(lastOk, state.now, text) { lastOk?.let { text.moment(it, text.dayOf(state.now)) } },
                    onRetry = actions.onRefresh,
                    modifier = Modifier.pageWidth().padding(start = Spacing.l, top = Spacing.xs, bottom = Spacing.xs),
                )
            } else {
                UnreadableNote(
                    text = stringResource(kind, stringResource(item.reason.text)),
                    modifier = Modifier.pageWidth().padding(vertical = Spacing.xs),
                )
            }
        }
        if (refreshFailed) {
            item(key = "error", contentType = "error") {
                ErrorLine(text = stringResource(R.string.refresh_failed), onRetry = actions.onRefresh)
            }
        }
        when {
            state.total == 0 -> item(key = "empty", contentType = "empty") {
                EmptyState(
                    text = stringResource(R.string.apps_none),
                    actionLabel = stringResource(R.string.action_refresh),
                    onAction = actions.onRefresh,
                )
            }
            state.rows.isEmpty() -> item(key = "empty", contentType = "empty") {
                EmptyState(
                    text = stringResource(R.string.apps_no_match),
                    actionLabel = stringResource(R.string.filter_clear),
                    onAction = actions.onClearFilters,
                )
            }
            else -> {
                item(key = "count", contentType = "count") { SectionTitle(countText(shown = state.rows.size, total = state.total)) }
                itemsIndexed(state.rows, key = { _, row -> "app:${row.packageName}" }, contentType = { _, _ -> "app" }) { index, row ->
                    AppRow(
                        row = row,
                        position = GroupPosition.of(index, state.rows.size),
                        sort = state.sort,
                        accessReadable = accessReadable,
                        now = state.now,
                        onOpen = actions.onOpenApp,
                    )
                }
            }
        }
    }
}

@Composable
private fun countText(shown: Int, total: Int): String =
    if (shown == total) {
        pluralStringResource(R.plurals.apps_count, total, total)
    } else {
        pluralStringResource(R.plurals.apps_count_filtered, total, shown, total)
    }

@Composable
private fun AppRow(
    row: AppRowUi,
    position: GroupPosition,
    sort: AppSort,
    accessReadable: Boolean,
    now: Long,
    onOpen: (String) -> Unit,
) {
    val resources = LocalResources.current
    val summary = remember(row, sort, accessReadable, now, resources) { rowSummary(resources, row, sort, now, accessReadable) }
    ListRow(
        title = row.name,
        position = position,
        modifier = Modifier.testTag(TestTags.APP_ROW),
        summary = summary,
        leading = { AppIconImage(row.packageName, row.versionCode, Modifier.size(RowIconSize)) },
        trailing = row.severity?.let { severity -> { SeverityBadge(severity) } },
        trailingBelow = isLargeText(),
        onClick = { onOpen(row.packageName) },
    )
}

/** 一行摘要里最多列几类权限，再多的写成 "+2"。 */
private const val SUMMARY_CATEGORIES = 3

private const val SEPARATOR = " · "

/**
 * 一行的摘要，例如"有权限：位置、相机 · 7 天后台流量 120 MB"。
 *
 * 权限那一段前面写明"有权限"，和详情页摘要里是同一句: 光摆几个词，看不出是"有权限"还是"用过"。
 *
 * 按最近访问或安装时间排序时，把那个时间放在最前面，这样看得出为什么是这个顺序。
 * 访问记录读不到（[accessReadable] 是 false）时写"读不到"，不写成"没有访问记录": 读不到不等于没有。
 * 没有可写的东西时返回 null（这一行只显示名称）。
 */
internal fun rowSummary(resources: Resources, row: AppRowUi, sort: AppSort, now: Long, accessReadable: Boolean = true): String? {
    val parts = ArrayList<String>()
    when (sort) {
        AppSort.LAST_ACCESS -> parts += when {
            !accessReadable -> resources.getString(R.string.apps_summary_access_unreadable)
            row.latestAccess == null -> resources.getString(R.string.apps_summary_no_access)
            else -> {
                val ago = DateUtils.getRelativeTimeSpanString(row.latestAccess, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
                resources.getString(R.string.apps_summary_last_access, ago)
            }
        }
        AppSort.INSTALLED -> {
            val date = DateFormat.getDateInstance(DateFormat.MEDIUM, resources.configuration.locales[0]).format(Date(row.firstInstall))
            parts += resources.getString(R.string.apps_summary_installed, date)
        }
        else -> Unit
    }
    if (row.granted.isNotEmpty()) {
        val names = row.granted.take(SUMMARY_CATEGORIES).map { resources.getString(it.label) }
        val more = row.granted.size - SUMMARY_CATEGORIES
        parts += grantedSummary(resources, if (more > 0) names + resources.getString(R.string.apps_summary_more, more) else names)
    }
    val bytes = row.backgroundBytes
    if (bytes != null && bytes > 0) {
        val text = if (row.sharedUid) R.string.apps_summary_traffic_shared else R.string.apps_summary_traffic
        parts += resources.getString(text, ByteFormat.format(bytes).display())
    }
    return if (parts.isEmpty()) null else parts.joinToString(SEPARATOR)
}

/**
 * "有权限：位置、相机、麦克风"。应用列表和详情页的摘要都用它，两处是同一句话。
 *
 * 几类之间用顿号（英文是逗号）连，不用"·": 列表的摘要里"·"是用来隔开不同的事的。
 */
internal fun grantedSummary(resources: Resources, names: List<String>): String =
    resources.getString(R.string.detail_summary_granted, names.reduce { all, name -> resources.getString(R.string.list_join, all, name) })

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit) {
    val focus = LocalFocusManager.current
    TextField(
        value = query,
        onValueChange = onQuery,
        modifier = Modifier.pageWidth().padding(top = Spacing.xs),
        singleLine = true,
        placeholder = { Text(stringResource(R.string.apps_search_hint)) },
        leadingIcon = { Icon(AppIcons.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQuery("") }) {
                    Icon(AppIcons.Close, contentDescription = stringResource(R.string.apps_search_clear))
                }
            }
        },
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
    )
}

@Composable
private fun FilterChips(filter: AppFilter, actions: AppsActions) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = Spacing.page, vertical = Spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        if (filter.isActive) {
            AssistChip(
                onClick = actions.onClearFilters,
                label = { Text(stringResource(R.string.filter_clear)) },
                leadingIcon = { ChipIcon(AppIcons.Close) },
            )
        }
        ToggleChip(R.string.filter_user, AppKind.USER in filter.kinds) { actions.onToggleKind(AppKind.USER) }
        ToggleChip(R.string.filter_system, AppKind.SYSTEM in filter.kinds) { actions.onToggleKind(AppKind.SYSTEM) }
        ToggleChip(R.string.filter_alerts, filter.withFindings, actions.onToggleWithFindings)
        CategoryChip(R.string.filter_permission, PermissionCategories, filter.granted, actions.onToggleGranted)
        CategoryChip(R.string.filter_accessed, AccessCategories, filter.accessed, actions.onToggleAccessed)
        ToggleChip(R.string.filter_no_launcher, filter.noLauncher, actions.onToggleNoLauncher)
    }
}

@Composable
private fun ChipIcon(icon: ImageVector) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(scaledIconSize(18.dp)))
}

@Composable
private fun ToggleChip(@StringRes label: Int, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(stringResource(label)) },
        leadingIcon = if (selected) ({ ChipIcon(AppIcons.Check) }) else null,
    )
}

/** 一个点开是类别清单的筛选标签。清单里可以勾几项，勾完点外面关掉。 */
@Composable
private fun CategoryChip(
    @StringRes label: Int,
    categories: List<DataCategory>,
    selected: Set<DataCategory>,
    onToggle: (DataCategory) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        val text = when (selected.size) {
            0 -> stringResource(label)
            1 -> stringResource(R.string.filter_one, stringResource(label), stringResource(selected.first().label))
            else -> stringResource(R.string.filter_many, stringResource(label), selected.size)
        }
        FilterChip(
            selected = selected.isNotEmpty(),
            onClick = { open = true },
            label = { Text(text) },
            trailingIcon = { ChipIcon(AppIcons.ExpandMore) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (category in categories) {
                val checked = category in selected
                DropdownMenuItem(
                    text = { Text(stringResource(category.label)) },
                    onClick = { onToggle(category) },
                    modifier = Modifier.semantics { this.selected = checked },
                    leadingIcon = {
                        // 没勾的留一个同样大的空位，文字才对得齐。
                        if (checked) ChipIcon(AppIcons.Check) else Box(Modifier.size(scaledIconSize(18.dp)))
                    },
                )
            }
        }
    }
}

@Composable
private fun SortMenu(current: AppSort, onSort: (AppSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(AppIcons.Sort, contentDescription = stringResource(R.string.apps_sort)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (sort in AppSort.entries) {
                val checked = sort == current
                DropdownMenuItem(
                    text = { Text(stringResource(sort.label)) },
                    onClick = {
                        open = false
                        onSort(sort)
                    },
                    modifier = Modifier.semantics { this.selected = checked },
                    leadingIcon = { if (checked) ChipIcon(AppIcons.Check) else Box(Modifier.size(scaledIconSize(18.dp))) },
                )
            }
        }
    }
}

/** 有对应权限（或特殊权限）的类别。剪贴板、录屏没有权限可查，所以不在这个清单里。 */
internal val PermissionCategories: List<DataCategory> =
    (PermissionCatalog.CATEGORY_BY_PERMISSION.values + SpecialAccessType.entries.mapNotNull(PermissionCatalog::categoryOf)).distinct().sorted()

/** 访问记录里看得到的类别。 */
internal val AccessCategories: List<DataCategory> = OpCatalog.CATEGORY_BY_OP.values.distinct().sorted()

internal val DataCategory.label: Int
    @StringRes get() = when (this) {
        DataCategory.LOCATION -> R.string.category_location
        DataCategory.CAMERA -> R.string.category_camera
        DataCategory.MICROPHONE -> R.string.category_microphone
        DataCategory.CONTACTS -> R.string.category_contacts
        DataCategory.CALL_LOG -> R.string.category_call_log
        DataCategory.SMS -> R.string.category_sms
        DataCategory.CALENDAR -> R.string.category_calendar
        DataCategory.ACCOUNTS -> R.string.category_accounts
        DataCategory.DEVICE_ID -> R.string.category_device_id
        DataCategory.STORAGE -> R.string.category_storage
        DataCategory.SENSORS -> R.string.category_sensors
        DataCategory.NEARBY -> R.string.category_nearby
        DataCategory.CLIPBOARD -> R.string.category_clipboard
        DataCategory.USAGE_STATS -> R.string.category_usage_stats
        DataCategory.SCREEN_CAPTURE -> R.string.category_screen_capture
        DataCategory.OVERLAY -> R.string.category_overlay
        DataCategory.NOTIFICATIONS -> R.string.category_notifications
    }

private val AppSort.label: Int
    @StringRes get() = when (this) {
        AppSort.SEVERITY -> R.string.sort_severity
        AppSort.NAME -> R.string.sort_name
        AppSort.BACKGROUND_TRAFFIC -> R.string.sort_background
        AppSort.LAST_ACCESS -> R.string.sort_last_access
        AppSort.INSTALLED -> R.string.sort_installed
    }

/** 横幅里有没有说到这一种数据读不到。 */
private fun MissingGrants.covers(kind: UnreadableKind): Boolean = when (kind) {
    UnreadableKind.APPS -> false
    UnreadableKind.ACCESS -> accessRecords
    UnreadableKind.TRAFFIC -> usageAccess
}

/** "读不到某一种数据"那句话。应用列表读不到时不用这种一句话的说明（见 AppsUnreadNotice），所以是 null。 */
private val UnreadableKind.text: Int?
    @StringRes get() = when (this) {
        UnreadableKind.APPS -> null
        UnreadableKind.ACCESS -> R.string.unreadable_access
        UnreadableKind.TRAFFIC -> R.string.unreadable_traffic
    }

private val Reading.Reason.text: Int
    @StringRes get() = when (this) {
        Reading.Reason.NOT_GRANTED -> R.string.diag_reason_not_granted
        Reading.Reason.FAILED -> R.string.diag_reason_failed
        Reading.Reason.UNSUPPORTED -> R.string.diag_reason_unsupported
    }
