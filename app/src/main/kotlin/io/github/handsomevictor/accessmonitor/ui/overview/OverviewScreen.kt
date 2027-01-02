package io.github.handsomevictor.accessmonitor.ui.overview

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.overview.TrafficRange
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.apps.label
import io.github.handsomevictor.accessmonitor.ui.charts.MiniBarCompact
import io.github.handsomevictor.accessmonitor.ui.components.AppsUnreadNotice
import io.github.handsomevictor.accessmonitor.ui.components.EmptyPage
import io.github.handsomevictor.accessmonitor.ui.components.ErrorLine
import io.github.handsomevictor.accessmonitor.ui.components.GroupPosition
import io.github.handsomevictor.accessmonitor.ui.components.ListRow
import io.github.handsomevictor.accessmonitor.ui.components.PageScaffold
import io.github.handsomevictor.accessmonitor.ui.components.RowIconSize
import io.github.handsomevictor.accessmonitor.ui.components.SegmentedChoice
import io.github.handsomevictor.accessmonitor.ui.components.SeverityBadge
import io.github.handsomevictor.accessmonitor.ui.components.SkeletonList
import io.github.handsomevictor.accessmonitor.ui.components.UnreadableNote
import io.github.handsomevictor.accessmonitor.ui.components.isLargeText
import io.github.handsomevictor.accessmonitor.ui.components.pageWidth
import io.github.handsomevictor.accessmonitor.ui.components.scaledIconSize
import io.github.handsomevictor.accessmonitor.ui.detail.note
import io.github.handsomevictor.accessmonitor.ui.detail.title
import io.github.handsomevictor.accessmonitor.ui.feed.FeedRow
import io.github.handsomevictor.accessmonitor.ui.icons.AppIconImage
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons
import io.github.handsomevictor.accessmonitor.ui.onboarding.MissingGrants
import io.github.handsomevictor.accessmonitor.ui.onboarding.OnboardingStep
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import io.github.handsomevictor.accessmonitor.ui.theme.tabularNumbers

/** 总览页上用户能做的事。 */
@Stable
class OverviewActions(
    val onRefresh: () -> Unit = {},
    val onSettings: () -> Unit = {},
    val onOpenApp: (String) -> Unit = {},

    /** "需要关注"展开看全部，或者收回去。 */
    val onToggleAlerts: () -> Unit = {},

    /** "其他（知道就行）"那一组展开或者收回去。 */
    val onToggleNoted: () -> Unit = {},

    /** 去应用页，只看最近访问过这一类数据的 App。 */
    val onShowAccessed: (DataCategory) -> Unit = {},
    val onSelectRange: (TrafficRange) -> Unit = {},

    /** 去动态页。 */
    val onOpenFeed: () -> Unit = {},

    /** 打开引导，停在指定的那一步。 */
    val onSetUp: (OnboardingStep) -> Unit = {},
)

/**
 * 总览页: 最上面一段状态（监控着多少个 App、上次什么时候检查的、缺什么授权），下面四张卡片。可以下拉刷新。
 *
 * 四张卡片各管各的: 读不到的那一张说读不到和原因，不显示成 0，也不影响别的卡片。
 * 一次都没检查过时不画四张空卡片，整页只说"还没有检查过"。
 *
 * @param notice 标题下面、内容上面的一条横幅（"有新版本"）。没有时什么都不画。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OverviewScreen(state: OverviewUiState, actions: OverviewActions, notice: @Composable () -> Unit = {}) {
    PageScaffold(
        title = stringResource(R.string.tab_overview),
        pinned = true,
        actions = {
            IconButton(onClick = actions.onSettings) { Icon(AppIcons.Settings, contentDescription = stringResource(R.string.settings_title)) }
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            notice()
            PullToRefreshBox(
                isRefreshing = state.refreshing,
                onRefresh = actions.onRefresh,
                modifier = Modifier.fillMaxSize(),
            ) {
                when {
                    // 第一批结果还没到，或者第一次检查正在进行: 这时什么结论都不能下。
                    state.loading || (!state.everRefreshed && state.refreshing) -> SkeletonList(modifier = Modifier.padding(top = Spacing.s))
                    !state.everRefreshed -> Unchecked(state = state, actions = actions)
                    else -> Cards(state = state, actions = actions)
                }
            }
        }
    }
}

/** 一次都没检查过: 整页只说这一件事，带一个刷新按钮。 */
@Composable
private fun Unchecked(state: OverviewUiState, actions: OverviewActions) {
    Column(modifier = Modifier.fillMaxSize()) {
        if (state.refreshFailed) ErrorLine(text = stringResource(R.string.refresh_failed), onRetry = actions.onRefresh)
        EmptyPage(
            icon = AppIcons.Refresh,
            title = stringResource(R.string.feed_unchecked_title),
            text = stringResource(R.string.feed_unchecked),
            actionLabel = stringResource(R.string.action_refresh),
            onAction = actions.onRefresh,
        )
    }
}

/**
 * 状态和四张卡片。
 *
 * 一张卡片不是一个整块，而是连在一起的几项（标题、一行一行的内容、收尾）: "需要关注"展开以后可能有几百条，
 * 拆开了列表才能只画屏幕上看得到的那几行。
 */
@Composable
private fun Cards(state: OverviewUiState, actions: OverviewActions) {
    val resources = LocalResources.current
    val text = remember(resources) { OverviewText(resources) }
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag(TestTags.OVERVIEW_LIST),
        contentPadding = PaddingValues(bottom = Spacing.xl),
    ) {
        item(key = "status", contentType = "status") {
            Column {
                Status(state = state, text = text, onRetry = actions.onRefresh)
                // 往里缩一格，和上面的状态文字左边对齐。
                // 读不到应用列表时上面已经说了，也带着"重试": 这里不再多一句"刷新失败"。
                if (state.refreshFailed && state.appsUnreadable == null) {
                    ErrorLine(
                        text = stringResource(R.string.refresh_failed),
                        onRetry = actions.onRefresh,
                        modifier = Modifier.padding(start = Spacing.l),
                    )
                }
            }
        }
        alerts(state, actions)
        access(state, actions)
        traffic(state, actions, text)
        changes(state, actions, text)
    }
}

/**
 * 最上面的状态: 监控着多少个 App、上次什么时候检查的、缺什么授权。不是卡片。
 *
 * 这次没读到应用列表时换成一处说明: "正在监控 N 个应用"和"读不到应用列表"摆在一起是自相矛盾的，
 * 所以这时不写个数，只说没读到、下面是哪一次的结果，带一个"重试"。
 */
@Composable
private fun Status(state: OverviewUiState, text: OverviewText, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.pageWidth().padding(start = Spacing.l, top = Spacing.s, end = Spacing.l),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        if (state.appsUnreadable != null) {
            val lastOk = state.appsLastOk
            AppsUnreadNotice(
                lastOk = remember(lastOk, state.today, text) { lastOk?.let { text.moment(it, state.today) } },
                onRetry = onRetry,
            )
        } else {
            Text(
                pluralStringResource(R.plurals.overview_monitoring, state.appCount, state.appCount),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            val last = state.lastRefresh
            if (last != null) {
                val checked = remember(last, state.lastRefreshDay, state.today, text) { text.checked(last, state.lastRefreshDay, state.today) }
                Text(
                    stringResource(R.string.overview_last_check, checked),
                    style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val missing = state.missingGrants
        if (missing != null) UnreadableNote(text = stringResource(missing.text), modifier = Modifier.padding(top = Spacing.xs))
    }
}

// ---------------------------------------------------------------- 卡片 1: 需要关注

private fun LazyListScope.alerts(state: OverviewUiState, actions: OverviewActions) {
    item(key = "alerts", contentType = "title") {
        CardPiece(CardPart.TOP, modifier = Modifier.padding(top = Spacing.l)) { CardTitle(stringResource(R.string.overview_alerts_title)) }
    }
    val noted = state.noted.isNotEmpty()
    // 多于先显示的那几条时，那几条下面有"展开全部 / 收起"。
    val more = state.alertCount > state.alerts.size || state.alertsExpanded
    if (state.alerts.isEmpty()) {
        // 没有高和中的提示。下面还有"知道就行"的那一组时，这句话不是卡片的最后一段。
        item(key = "alerts:none", contentType = "message") {
            CardPiece(if (noted) CardPart.MIDDLE else CardPart.BOTTOM) {
                when {
                    // 读不到 App、手头也没有提示: 不知道有没有，不说"没有"。
                    state.appsUnreadable != null -> Message(stringResource(R.string.overview_alerts_unknown))
                    state.alertsPartial -> Message(stringResource(R.string.overview_alerts_none_partial))
                    else -> AllClear(stringResource(R.string.overview_alerts_none))
                }
            }
        }
        if (!noted) return
    } else {
        itemsIndexed(state.alerts, key = { _, row -> "alert:${row.packageName}:${row.rule.name}" }, contentType = { _, _ -> "alert" }) { _, row ->
            AlertRow(row = row, onOpen = actions.onOpenApp)
        }
        if (more) {
            item(key = "alerts:more", contentType = "footer") {
                CardPiece(CardPart.MIDDLE) {
                    FooterButton(
                        label = if (state.alertsExpanded) {
                            stringResource(R.string.overview_alerts_collapse)
                        } else {
                            pluralStringResource(R.plurals.overview_alerts_expand, state.alertCount, state.alertCount)
                        },
                        onClick = actions.onToggleAlerts,
                    )
                }
            }
        }
    }
    if (noted) {
        item(key = "alerts:noted", contentType = "noted") {
            CardPiece(CardPart.MIDDLE) {
                // 上面紧挨着的是一行提示时，那一行自己带着分隔线；是一句话或者按钮时这里补一条。
                if (state.alerts.isEmpty() || more) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                NotedHeader(count = state.noted.size, open = state.notedExpanded, onToggle = actions.onToggleNoted)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
        if (state.notedExpanded) {
            itemsIndexed(state.noted, key = { _, row -> "noted:${row.packageName}:${row.rule.name}" }, contentType = { _, _ -> "alert" }) { _, row ->
                AlertRow(row = row, onOpen = actions.onOpenApp)
            }
        }
    }
    item(key = "alerts:levels", contentType = "footer") { CardPiece(CardPart.BOTTOM) { Levels() } }
}

/** 一条提示: 哪个 App、什么事、什么级别。点了去那个 App 的详情页。 */
@Composable
private fun AlertRow(row: AlertRowUi, onOpen: (String) -> Unit) {
    ListRow(
        title = row.appName,
        position = GroupPosition.MIDDLE,
        modifier = Modifier.testTag(TestTags.OVERVIEW_ALERT),
        summary = stringResource(row.rule.title),
        leading = { AppIconImage(row.packageName, row.versionCode, Modifier.size(RowIconSize)) },
        // 不只靠颜色: 标记里有图标和文字。
        trailing = { SeverityBadge(row.severity) },
        trailingBelow = isLargeText(),
        // 卡片由下面那一段收尾，所以每一行都是中间的一段。
        shape = cardShape(CardPart.MIDDLE),
        divider = true,
        onClick = { onOpen(row.packageName) },
    )
}

/**
 * "其他（知道就行） · N 条": 低和信息这两个级别的提示收在这一行后面，点了展开。
 *
 * 它们不用人去处理。和高、中的混在一起列出来，要紧的几条反而不显眼，所以默认收着。
 */
@Composable
private fun NotedHeader(count: Int, open: Boolean, onToggle: () -> Unit) {
    val state = stringResource(if (open) R.string.detail_state_expanded else R.string.detail_state_collapsed)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(TestTags.OVERVIEW_NOTED)
            .semantics { stateDescription = state }
            .clickable(onClick = onToggle)
            .heightIn(min = Spacing.touch)
            .padding(horizontal = Spacing.l, vertical = Spacing.s),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.overview_alerts_noted, count),
            style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        // 展开还是收起由这一行自己读出来，箭头只是装饰。
        Icon(
            AppIcons.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(scaledIconSize(ChevronSize)).rotate(if (open) 180f else 0f),
        )
    }
}

/**
 * "这些级别是什么意思": 平时是收着的一行小字，点开是四个级别各一句。
 *
 * 每一行右边的标记只写了"高""中"，没说它要人做什么。四句都摆出来太占地方，所以收着。
 */
@Composable
private fun Levels() {
    var open by rememberSaveable { mutableStateOf(false) }
    val state = stringResource(if (open) R.string.detail_state_expanded else R.string.detail_state_collapsed)
    Column(modifier = Modifier.fillMaxWidth().testTag(TestTags.OVERVIEW_LEVELS)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .semantics { stateDescription = state }
                .clickable { open = !open }
                .heightIn(min = Spacing.touch)
                .padding(horizontal = Spacing.l),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.overview_alerts_levels),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            // 展开还是收起由这一行自己读出来，箭头只是装饰。
            Icon(
                AppIcons.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(scaledIconSize(ChevronSize)).rotate(if (open) 180f else 0f),
            )
        }
        if (open) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = Spacing.l, end = Spacing.l, bottom = Spacing.l),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                for (severity in LEVELS) {
                    Text(stringResource(severity.note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** 四个级别，重的在前。 */
private val LEVELS: List<Severity> = Severity.entries.sortedDescending()

// ---------------------------------------------------------------- 卡片 2: 最近 24 小时的敏感访问

private fun LazyListScope.access(state: OverviewUiState, actions: OverviewActions) {
    val unreadable = state.accessUnreadable
    item(key = "access", contentType = "title") {
        CardPiece(CardPart.TOP, modifier = Modifier.padding(top = Spacing.l)) {
            CardTitle(
                text = stringResource(R.string.overview_access_title),
                // 下面只有"哪一类、几个应用"。有行可列时补一句: 用过本身不是问题，点进去看是谁。
                note = if (unreadable == null && state.access.isNotEmpty()) stringResource(R.string.overview_access_note) else null,
            )
        }
    }
    if (unreadable != null || state.access.isEmpty()) {
        item(key = "access:none", contentType = "message") {
            CardPiece(CardPart.BOTTOM) {
                when (unreadable) {
                    null -> Message(stringResource(R.string.overview_access_none))
                    Reading.Reason.NOT_GRANTED -> NeedsGrant(stringResource(R.string.overview_access_needs_grant)) { actions.onSetUp(OnboardingStep.ACCESS) }
                    else -> Unreadable(stringResource(R.string.unreadable_access, stringResource(unreadable.text)))
                }
            }
        }
        return
    }
    itemsIndexed(state.access, key = { _, row -> "access:${row.category.name}" }, contentType = { _, _ -> "access" }) { index, row ->
        val closes = index == state.access.lastIndex
        ListRow(
            title = stringResource(row.category.label),
            position = GroupPosition.MIDDLE,
            modifier = Modifier.testTag(TestTags.OVERVIEW_ACCESS),
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        pluralStringResource(R.plurals.apps_count, row.apps, row.apps),
                        style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // 箭头只是提示"点了会去别的页面"，读屏时不读。
                    Icon(
                        AppIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(scaledIconSize(ChevronSize)),
                    )
                }
            },
            trailingBelow = isLargeText(),
            shape = cardShape(if (closes) CardPart.BOTTOM else CardPart.MIDDLE),
            divider = !closes,
            onClick = { actions.onShowAccessed(row.category) },
        )
    }
}

// ---------------------------------------------------------------- 卡片 3: 后台流量前几名

private fun LazyListScope.traffic(state: OverviewUiState, actions: OverviewActions, text: OverviewText) {
    val unreadable = state.trafficUnreadable
    item(key = "traffic", contentType = "traffic-title") {
        CardPiece(CardPart.TOP, modifier = Modifier.padding(top = Spacing.l)) {
            CardTitle(stringResource(R.string.overview_traffic_title))
            // 读不到流量时换范围没有意义，不显示。
            if (unreadable == null) {
                SegmentedChoice(
                    options = TrafficRange.entries,
                    selected = state.range,
                    label = { stringResource(it.label) },
                    onSelect = actions.onSelectRange,
                    modifier = Modifier.padding(start = Spacing.l, end = Spacing.l, bottom = Spacing.s),
                )
            }
        }
    }
    if (unreadable != null) {
        item(key = "traffic:none", contentType = "message") {
            CardPiece(CardPart.BOTTOM) {
                if (unreadable == Reading.Reason.NOT_GRANTED) {
                    NeedsGrant(stringResource(R.string.overview_traffic_needs_grant)) { actions.onSetUp(OnboardingStep.USAGE) }
                } else {
                    Unreadable(stringResource(R.string.unreadable_traffic, stringResource(unreadable.text)))
                }
            }
        }
        return
    }
    itemsIndexed(state.traffic, key = { _, row -> "traffic:${row.packageName}" }, contentType = { _, _ -> "traffic" }) { _, row ->
        ListRow(
            title = remember(row, text) { text.trafficName(row) },
            position = GroupPosition.MIDDLE,
            modifier = Modifier.testTag(TestTags.OVERVIEW_TRAFFIC),
            summary = remember(row, text) { text.traffic(row) },
            leading = { AppIconImage(row.packageName, row.versionCode, Modifier.size(RowIconSize)) },
            below = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    // 和第一名比有多长（第一名是满的），一眼看出谁用得多。"占它全部流量的百分之几"只写在上面的摘要里。
                    MiniBarCompact(row.bar)
                    if (row.others > 0) {
                        Text(
                            stringResource(R.string.overview_traffic_shared_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            onClick = { actions.onOpenApp(row.packageName) },
        )
    }
    item(key = "traffic:note", contentType = "note") {
        CardPiece(CardPart.BOTTOM) {
            if (state.traffic.isEmpty()) Message(stringResource(R.string.overview_traffic_none), bottom = Spacing.s)
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = Spacing.l, top = if (state.traffic.isEmpty()) Spacing.xs else Spacing.m, end = Spacing.l, bottom = Spacing.l),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                Text(
                    remember(state.range, state.trafficSince, state.trafficRecordedSince, state.today, text) {
                        text.trafficNote(state.range, state.trafficSince, state.trafficRecordedSince, state.today)
                    },
                    style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // "后台"和"流量"这两个词各有一种常见的误解（"后台"是什么时候；"流量"是不是只算移动网络）: 在数的下面说清楚。
                Text(
                    stringResource(R.string.overview_traffic_background_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ---------------------------------------------------------------- 卡片 4: 最近变化

private fun LazyListScope.changes(state: OverviewUiState, actions: OverviewActions, text: OverviewText) {
    item(key = "changes", contentType = "title") {
        CardPiece(CardPart.TOP, modifier = Modifier.padding(top = Spacing.l)) { CardTitle(stringResource(R.string.overview_changes_title)) }
    }
    if (state.changes.isEmpty()) {
        item(key = "changes:none", contentType = "message") {
            CardPiece(CardPart.BOTTOM) { Message(stringResource(R.string.overview_changes_none)) }
        }
        return
    }
    itemsIndexed(state.changes, key = { _, change -> "change:${change.row.id}" }, contentType = { _, _ -> "change" }) { _, change ->
        // 和动态页是同一种行；点了去动态页，在那里能看到前后的变化。
        FeedRow(
            row = change.row,
            position = GroupPosition.MIDDLE,
            text = text.feed,
            onOpen = actions.onOpenApp,
            stamp = remember(change, state.today, text) { text.stamp(change.row.time, change.day, state.today) },
            onClick = actions.onOpenFeed,
        )
    }
    item(key = "changes:all", contentType = "footer") {
        CardPiece(CardPart.BOTTOM) { FooterButton(label = stringResource(R.string.overview_see_all), onClick = actions.onOpenFeed) }
    }
}

// ---------------------------------------------------------------- 卡片的零件

/** 一项在卡片里的位置。决定哪两个角是圆的。 */
private enum class CardPart { TOP, MIDDLE, BOTTOM }

/** 卡片的圆角用主题里的大圆角（docs/DESIGN.md），比列表组的大一号。 */
@Composable
private fun cardShape(part: CardPart): Shape {
    val whole = MaterialTheme.shapes.large
    return when (part) {
        CardPart.TOP -> whole.copy(bottomStart = ZeroCornerSize, bottomEnd = ZeroCornerSize)
        CardPart.MIDDLE -> RectangleShape
        CardPart.BOTTOM -> whole.copy(topStart = ZeroCornerSize, topEnd = ZeroCornerSize)
    }
}

/** 卡片的一段，内容自己定。和 [ListRow] 用同一种底色，所以可以和它连在一起。 */
@Composable
private fun CardPiece(part: CardPart, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .pageWidth()
            .clip(cardShape(part))
            .background(MaterialTheme.colorScheme.surfaceContainerLow),
        content = content,
    )
}

/**
 * 卡片的标题。读屏时算一个标题，可以按标题跳着听。
 *
 * @param note 标题下面的一句小字，说明这张卡片里的数怎么看。可以没有。
 */
@Composable
private fun CardTitle(text: String, note: String? = null) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = Spacing.l, top = Spacing.l, end = Spacing.l, bottom = if (note == null) Spacing.m else Spacing.xs)
            .semantics { heading() },
    )
    if (note != null) {
        Text(
            text = note,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(start = Spacing.l, end = Spacing.l, bottom = Spacing.m),
        )
    }
}

/** 卡片里的一句话（没有内容可列时）。 */
@Composable
private fun Message(text: String, bottom: Dp = Spacing.l) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(start = Spacing.l, end = Spacing.l, bottom = bottom),
    )
}

/** "没有需要关注的事": 一个对勾加一句话。只在确实检查过、也都读得到时用。 */
@Composable
private fun AllClear(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = Spacing.l, end = Spacing.l, bottom = Spacing.l),
        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 旁边的文字已经说了，图标不用再读一遍。
        Icon(AppIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(scaledIconSize(CheckSize)))
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

/** 这张卡片的数据读不到: 说读不到什么、为什么。 */
@Composable
private fun Unreadable(text: String) {
    UnreadableNote(text = text, modifier = Modifier.fillMaxWidth().padding(start = Spacing.l, end = Spacing.l, bottom = Spacing.l))
}

/** 这张卡片要先授权才有数据: 说要哪一项授权，带"去设置"。 */
@Composable
private fun NeedsGrant(text: String, onSetUp: () -> Unit) {
    Message(text, bottom = Spacing.xs)
    TextButton(onClick = onSetUp, modifier = Modifier.padding(start = Spacing.xs, bottom = Spacing.xs)) {
        Text(stringResource(R.string.grant_set_up))
    }
}

/** 卡片最下面的按钮（"展开全部""查看全部"）。 */
@Composable
private fun FooterButton(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.padding(horizontal = Spacing.xs, vertical = Spacing.xs)) { Text(label) }
}

private val ChevronSize = 20.dp
private val CheckSize = 24.dp

private val MissingGrants.text: Int
    @StringRes get() = when {
        usageAccess && accessRecords -> R.string.grant_banner_both
        usageAccess -> R.string.grant_banner_usage
        else -> R.string.grant_banner_access
    }

private val TrafficRange.label: Int
    @StringRes get() = when (this) {
        TrafficRange.DAY -> R.string.overview_range_day
        TrafficRange.WEEK -> R.string.overview_range_week
        TrafficRange.MONTH -> R.string.overview_range_month
    }

private val Reading.Reason.text: Int
    @StringRes get() = when (this) {
        Reading.Reason.NOT_GRANTED -> R.string.diag_reason_not_granted
        Reading.Reason.FAILED -> R.string.diag_reason_failed
        Reading.Reason.UNSUPPORTED -> R.string.diag_reason_unsupported
    }
