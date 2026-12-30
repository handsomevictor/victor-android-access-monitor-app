package io.github.handsomevictor.accessmonitor.ui.feed

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.feed.FeedChange
import io.github.handsomevictor.accessmonitor.core.feed.FeedKind
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.components.EmptyPage
import io.github.handsomevictor.accessmonitor.ui.components.ErrorLine
import io.github.handsomevictor.accessmonitor.ui.components.GroupPosition
import io.github.handsomevictor.accessmonitor.ui.components.ListRow
import io.github.handsomevictor.accessmonitor.ui.components.PageScaffold
import io.github.handsomevictor.accessmonitor.ui.components.RowIconSize
import io.github.handsomevictor.accessmonitor.ui.components.SectionTitle
import io.github.handsomevictor.accessmonitor.ui.components.SeverityBadge
import io.github.handsomevictor.accessmonitor.ui.components.SkeletonList
import io.github.handsomevictor.accessmonitor.ui.components.Tag
import io.github.handsomevictor.accessmonitor.ui.components.UnreadableNote
import io.github.handsomevictor.accessmonitor.ui.components.isLargeText
import io.github.handsomevictor.accessmonitor.ui.components.pageWidth
import io.github.handsomevictor.accessmonitor.ui.components.scaledIconSize
import io.github.handsomevictor.accessmonitor.ui.icons.AppIconImage
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import io.github.handsomevictor.accessmonitor.ui.theme.tabularNumbers

/** 动态页上用户能做的事。 */
@Stable
class FeedActions(
    val onToggleKind: (FeedKind) -> Unit = {},

    /** 只看一个 App。null 是看全部。 */
    val onSelectApp: (String?) -> Unit = {},
    val onClearFilters: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onOpenApp: (String) -> Unit = {},
)

/**
 * 动态页: 标题和筛选标签固定在上面，下面是按天分组的变化记录，新的在前。可以下拉刷新。
 *
 * 没有内容时分三种情况说（见 [Blank]）: 还没检查过、检查过但没有变化、筛选以后没有。它们不能混成一句"没有变化"。
 *
 * @param initialPicker 一打开就弹出"只看一个应用"的选择框。只给截图测试用。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedScreen(state: FeedUiState, actions: FeedActions, initialPicker: Boolean = false) {
    var picking by rememberSaveable { mutableStateOf(initialPicker) }
    PageScaffold(title = stringResource(R.string.tab_feed), pinned = true) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            // 一条记录都没有时筛选标签没有用处，不显示: 空状态的页面上只留说明。
            if (state.hasRecords || state.filtered) {
                FilterChips(state = state, actions = actions, onPickApp = { picking = true })
            }
            PullToRefreshBox(
                isRefreshing = state.refreshing,
                onRefresh = actions.onRefresh,
                modifier = Modifier.fillMaxSize(),
            ) {
                when {
                    // 第一批结果还没到，或者第一次检查正在进行: 这时不能说"没有变化"。
                    state.loading || (!state.everRefreshed && state.refreshing) -> SkeletonList(modifier = Modifier.padding(top = Spacing.s))
                    state.days.isEmpty() -> Blank(state = state, actions = actions)
                    else -> FeedList(state = state, actions = actions)
                }
            }
        }
    }
    if (picking) {
        AppPicker(
            apps = state.apps,
            selected = state.app?.packageName,
            onSelect = { packageName ->
                picking = false
                actions.onSelectApp(packageName)
            },
            onDismiss = { picking = false },
        )
    }
}

/** 列表上面的说明: 读不到已装的 App（发现不了变化）、刷新失败。 */
@Composable
private fun Notes(state: FeedUiState, onRefresh: () -> Unit) {
    val unreadable = state.unreadable
    if (unreadable != null) {
        UnreadableNote(
            text = stringResource(R.string.unreadable_apps, stringResource(unreadable.text)),
            modifier = Modifier.pageWidth().padding(vertical = Spacing.xs),
        )
    }
    if (state.refreshFailed) ErrorLine(text = stringResource(R.string.refresh_failed), onRetry = onRefresh)
}

/** 没有一条可显示时的整页说明。 */
@Composable
private fun Blank(state: FeedUiState, actions: FeedActions) {
    Column(modifier = Modifier.fillMaxSize()) {
        Notes(state = state, onRefresh = actions.onRefresh)
        when {
            state.filtered -> EmptyPage(
                icon = AppIcons.Search,
                title = stringResource(R.string.feed_no_match_title),
                text = stringResource(R.string.feed_no_match),
                actionLabel = stringResource(R.string.filter_clear),
                onAction = actions.onClearFilters,
            )
            !state.everRefreshed -> EmptyPage(
                icon = AppIcons.Feed,
                title = stringResource(R.string.feed_unchecked_title),
                text = stringResource(R.string.feed_unchecked),
                actionLabel = stringResource(R.string.action_refresh),
                onAction = actions.onRefresh,
            )
            else -> EmptyPage(
                icon = AppIcons.Feed,
                title = stringResource(R.string.feed_empty_title),
                text = stringResource(R.string.feed_empty),
            )
        }
    }
}

@Composable
private fun FeedList(state: FeedUiState, actions: FeedActions) {
    val listState = rememberLazyListState()
    // 换了筛选以后回到最上面。转屏后恢复时条件没变，所以不动。
    val signature = state.kinds.hashCode() * 31 + (state.app?.packageName?.hashCode() ?: 0)
    var shown by rememberSaveable { mutableIntStateOf(signature) }
    LaunchedEffect(signature) {
        if (shown != signature) {
            shown = signature
            listState.scrollToItem(0)
        }
    }
    val resources = LocalResources.current
    val text = remember(resources) { FeedText(resources) }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag(TestTags.FEED_LIST),
        contentPadding = PaddingValues(bottom = Spacing.xl),
    ) {
        if (state.unreadable != null || state.refreshFailed) {
            item(key = "notes", contentType = "notes") { Column { Notes(state = state, onRefresh = actions.onRefresh) } }
        }
        for (day in state.days) {
            item(key = "day:${day.day}", contentType = "day") { SectionTitle(text.day(day.day, state.today)) }
            itemsIndexed(day.rows, key = { _, row -> "row:${row.id}" }, contentType = { _, _ -> "row" }) { index, row ->
                FeedRow(row = row, position = GroupPosition.of(index, day.rows.size), text = text, onOpen = actions.onOpenApp)
            }
        }
        if (state.truncated) {
            item(key = "limit", contentType = "limit") {
                Text(
                    text = pluralStringResource(R.plurals.feed_limit_note, FeedViewModel.LIMIT, FeedViewModel.LIMIT),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.pageWidth().padding(start = Spacing.l, top = Spacing.l, end = Spacing.l),
                )
            }
        }
    }
}

/**
 * 一条变化: 图标、应用名、一句话说发生了什么，右边是时间。
 *
 * 点一下去这个 App 的详情页。已经卸载的也能点: 详情页会写明它已卸载，以前的记录还在。
 *
 * 总览页的"最近变化"也用它，所以两个页面上同一条变化长得一样。
 *
 * @param stamp 右边写的时间。不给时只写几点几分（动态页按天分组，哪一天已经写在组的标题里）。
 * @param onClick 点这一行做什么。不给时去这个 App 的详情页。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FeedRow(
    row: FeedRowUi,
    position: GroupPosition,
    text: FeedText,
    onOpen: (String) -> Unit,
    stamp: String? = null,
    onClick: (() -> Unit)? = null,
) {
    val sentence = remember(row.change, row.installerLabel, text) { text.change(row.change, row.installerLabel) }
    val time = stamp ?: remember(row.time, text) { text.clock(row.time) }
    val severity = row.severity
    // "已卸载"这一行本身已经说了，不用再贴一个标签。
    val removed = !row.installed && row.change != FeedChange.Removed
    ListRow(
        title = row.appName,
        position = position,
        modifier = Modifier.testTag(TestTags.FEED_ROW),
        summary = sentence,
        leading = { AppIconImage(row.packageName, row.versionCode, Modifier.size(RowIconSize)) },
        below = if (severity != null || removed) {
            {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    // 不只靠颜色: 标记里有图标和文字。
                    if (severity != null) SeverityBadge(severity)
                    if (removed) Tag(stringResource(R.string.feed_tag_removed))
                }
            }
        } else {
            null
        },
        trailing = {
            Text(time, style = MaterialTheme.typography.labelMedium.tabularNumbers(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        trailingBelow = isLargeText(),
        onClick = onClick ?: { onOpen(row.packageName) },
    )
}

/**
 * 筛选标签，可以横着滑。
 *
 * - 第一个是"只看一个应用": 点开是一张清单，选一个就生效。
 * - 后面每类变化一个: 点一下选上，再点一下取消，可以同时选几类（和应用页的筛选标签用法一样）。
 */
@Composable
private fun FilterChips(state: FeedUiState, actions: FeedActions, onPickApp: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = Spacing.page, vertical = Spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        if (state.filtered) {
            AssistChip(
                onClick = actions.onClearFilters,
                label = { Text(stringResource(R.string.filter_clear)) },
                leadingIcon = { ChipIcon(AppIcons.Close) },
            )
        }
        FilterChip(
            selected = state.app != null,
            onClick = onPickApp,
            label = { Text(state.app?.name ?: stringResource(R.string.feed_app_all)) },
            trailingIcon = { ChipIcon(AppIcons.ExpandMore) },
        )
        for (kind in FeedKind.entries) {
            val selected = kind in state.kinds
            FilterChip(
                selected = selected,
                onClick = { actions.onToggleKind(kind) },
                label = { Text(stringResource(kind.label)) },
                leadingIcon = if (selected) ({ ChipIcon(AppIcons.Check) }) else null,
            )
        }
    }
}

@Composable
private fun ChipIcon(icon: ImageVector) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(scaledIconSize(18.dp)))
}

/**
 * "只看一个应用"的选择框: 记录里出现过的 App，按名称排。点一项就生效并关掉。
 *
 * 清单可能有上百项，所以是只画看得见的那几行的列表。
 */
@Composable
private fun AppPicker(apps: List<FeedAppUi>, selected: String?, onSelect: (String?) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        title = { Text(stringResource(R.string.feed_app_pick)) },
        text = {
            LazyColumn(modifier = Modifier.selectableGroup()) {
                item(key = "all", contentType = "choice") {
                    Choice(label = stringResource(R.string.feed_app_all), selected = selected == null, onClick = { onSelect(null) })
                }
                items(apps, key = { "app:${it.packageName}" }, contentType = { "choice" }) { app ->
                    Choice(
                        label = if (app.installed) app.name else stringResource(R.string.feed_app_removed, app.name),
                        selected = app.packageName == selected,
                        onClick = { onSelect(app.packageName) },
                    )
                }
            }
        },
    )
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = Spacing.touch)
            .padding(vertical = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = Spacing.l))
    }
}

private val Reading.Reason.text: Int
    @StringRes get() = when (this) {
        Reading.Reason.NOT_GRANTED -> R.string.diag_reason_not_granted
        Reading.Reason.FAILED -> R.string.diag_reason_failed
        Reading.Reason.UNSUPPORTED -> R.string.diag_reason_unsupported
    }
