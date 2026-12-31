package io.github.handsomevictor.accessmonitor.ui.detail

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.capture.AppConnections
import io.github.handsomevictor.accessmonitor.core.capture.SeenLine
import io.github.handsomevictor.accessmonitor.core.chart.ChartRange
import io.github.handsomevictor.accessmonitor.core.chart.TrafficSplit
import io.github.handsomevictor.accessmonitor.core.chart.ValueUnit
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureText
import io.github.handsomevictor.accessmonitor.ui.charts.ChartSeries
import io.github.handsomevictor.accessmonitor.ui.charts.ChartState
import io.github.handsomevictor.accessmonitor.ui.charts.DailyBarChart
import io.github.handsomevictor.accessmonitor.ui.charts.MiniBar
import io.github.handsomevictor.accessmonitor.ui.charts.TimelineChart
import io.github.handsomevictor.accessmonitor.ui.components.GroupBox
import io.github.handsomevictor.accessmonitor.ui.components.GroupPosition
import io.github.handsomevictor.accessmonitor.ui.components.ListRow
import io.github.handsomevictor.accessmonitor.ui.components.SegmentedChoice
import io.github.handsomevictor.accessmonitor.ui.components.SkeletonChart
import io.github.handsomevictor.accessmonitor.ui.components.UnreadableNote
import io.github.handsomevictor.accessmonitor.ui.components.pageWidth
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import io.github.handsomevictor.accessmonitor.ui.theme.tabularNumbers

/**
 * 详情页上几张图各自"怎么看"的状态（隐藏了哪个系列、放大到哪、选中了哪个）。
 *
 * 放在页面这一层记着，不放在各张图里面: 图所在的那一块滚出屏幕、或者暂时换成"正在加载"时，这些状态不能丢。
 */
@Stable
internal class DetailChartStates(
    val timeline: ChartState,
    val share: ChartState,
    val traffic: ChartState,
    val usage: ChartState,
)

/** 访问时间线能选的范围，和流量、使用时长能选的范围（按天的图看 24 小时没有意义）。 */
private val TIMELINE_RANGES = listOf(ChartRange.DAY, ChartRange.WEEK, ChartRange.MONTH)
private val DAILY_RANGES = listOf(ChartRange.WEEK, ChartRange.MONTH)
private val SPLITS = listOf(TrafficSplit.GROUND, TrafficSplit.NETWORK)

private val ChartRange.label: Int
    @StringRes get() = when (this) {
        ChartRange.DAY -> R.string.overview_range_day
        ChartRange.WEEK -> R.string.overview_range_week
        ChartRange.MONTH -> R.string.overview_range_month
    }

private val TrafficSplit.label: Int
    @StringRes get() = when (this) {
        TrafficSplit.GROUND -> R.string.detail_traffic_split_ground
        TrafficSplit.NETWORK -> R.string.detail_traffic_split_network
    }

/**
 * 访问时间线: 这个应用什么时候用了哪类敏感数据。
 *
 * 读不到访问记录时不画图（空的图会被看成"没有访问"），写明原因；没授权的给一个去授权的入口。
 * 范围按钮、图、说明各是列表里的一项: 滚动时一项一项地生成，不用一下子生成一大块。
 */
internal fun LazyListScope.timelineSection(state: AppDetailUiState, chart: ChartState, text: DetailText, actions: DetailActions) {
    item(key = "h-timeline", contentType = "heading") { Heading(stringResource(R.string.detail_section_timeline)) }
    when (val section = state.timeline) {
        SectionUi.Loading -> item(key = "timeline-loading", contentType = "skeleton") { SkeletonChart(Modifier.pageWidth().padding(top = Spacing.s)) }
        is SectionUi.Unreadable -> item(key = "timeline-unreadable", contentType = "note") {
            Unreadable(
                reason = section.reason,
                needsGrant = R.string.detail_timeline_needs_grant,
                unreadable = R.string.unreadable_access,
                text = text,
                onSetUp = actions.onSetUpAccess,
            )
        }
        is SectionUi.Ready -> {
            val content = section.content
            item(key = "timeline-range", contentType = "chips") {
                SegmentedChoice(
                    options = TIMELINE_RANGES,
                    modifier = Modifier.pageWidth(),
                    selected = state.timelineRange,
                    label = { stringResource(it.label) },
                    tag = { TestTags.rangeChip(TestTags.DETAIL_TIMELINE, it.name) },
                    onSelect = { range ->
                        // 换了范围，原来放大到的那一段和选中的标记就不作数了。
                        chart.reset()
                        chart.select(null)
                        actions.onTimelineRange(range)
                    },
                )
            }
            val empty = content.data.isEmpty
            if (empty) {
                item(key = "timeline-none", contentType = "text") { Paragraph(stringResource(R.string.detail_timeline_none)) }
            } else {
                item(key = "timeline", contentType = "timeline") {
                    ChartCard(GroupPosition.ONLY, Modifier.testTag(TestTags.DETAIL_TIMELINE)) {
                        TimelineChart(data = content.data, state = chart, today = state.today, opLabel = remember(text) { text::op })
                    }
                }
            }
            item(key = "timeline-note", contentType = "note") {
                Column {
                    // 没有图的时候不说"每个标记": 说检查是怎么做的，"没有记录到"不等于"没有访问过"。
                    Note(stringResource(if (empty) R.string.detail_timeline_none_note else R.string.detail_timeline_note), inset = !empty)
                    content.recordedSince?.let { Note(stringResource(R.string.detail_timeline_since, text.time(it, state.today)), inset = !empty) }
                }
            }
        }
    }
}

/**
 * 流量: 这段时间一共用了多少、后台占多少，和每天的柱状图。
 *
 * 流量是手机按"一组应用"记的: 几个应用的流量记在一起时分不开，这里明说是它们的合计。
 */
internal fun LazyListScope.trafficSection(state: AppDetailUiState, share: ChartState, chart: ChartState, text: DetailText, actions: DetailActions) {
    item(key = "h-traffic", contentType = "heading") { Heading(stringResource(R.string.detail_section_traffic)) }
    when (val section = state.traffic) {
        SectionUi.Loading -> item(key = "traffic-loading", contentType = "skeleton") { SkeletonChart(Modifier.pageWidth().padding(top = Spacing.s)) }
        is SectionUi.Unreadable -> item(key = "traffic-unreadable", contentType = "note") {
            Unreadable(
                reason = section.reason,
                needsGrant = R.string.detail_traffic_needs_grant,
                unreadable = R.string.unreadable_traffic,
                text = text,
                onSetUp = actions.onSetUpUsage,
            )
        }
        is SectionUi.Ready -> {
            val content = section.content
            item(key = "traffic-range", contentType = "chips") {
                Column {
                    SegmentedChoice(
                        options = DAILY_RANGES,
                        modifier = Modifier.pageWidth(),
                        selected = state.trafficRange,
                        label = { stringResource(it.label) },
                        tag = { TestTags.rangeChip(TestTags.DETAIL_TRAFFIC, it.name) },
                        onSelect = { range ->
                            chart.reset()
                            chart.select(null)
                            actions.onTrafficRange(range)
                        },
                    )
                    if (content.others > 0) {
                        Note(pluralStringResource(R.plurals.detail_traffic_shared, content.others, content.others), inset = false)
                    }
                }
            }
            // 有记录的那些天里一点流量都没有，才说"没有用流量"。全是没有记录的天时照样画图: 图上标着"没有记录"。
            val none = content.chart.isEmpty && content.chart.bars.any { it.known }
            if (none) {
                item(key = "traffic-none", contentType = "text") { Paragraph(stringResource(R.string.detail_traffic_none)) }
            } else {
                item(key = "traffic-summary", contentType = "share") {
                    ChartCard(GroupPosition.FIRST, Modifier.testTag(TestTags.DETAIL_TRAFFIC_SUMMARY)) {
                        Text(
                            remember(content.total, text) { text.trafficTotal(content.total) },
                            style = MaterialTheme.typography.titleMedium.tabularNumbers(),
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            remember(content.background, content.total, text) { text.trafficBackground(content.background, content.total) },
                            style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        MiniBar(
                            values = remember(content.background, content.foreground) { listOf(content.background, content.foreground) },
                            series = ChartSeries.ground(),
                            state = share,
                        )
                    }
                }
                item(key = "traffic", contentType = "bars") {
                    ChartCard(GroupPosition.LAST, Modifier.testTag(TestTags.DETAIL_TRAFFIC)) {
                        SegmentedChoice(
                            options = SPLITS,
                            selected = state.trafficSplit,
                            label = { stringResource(it.label) },
                            tag = { TestTags.SPLIT_CHIP + it.name },
                            onSelect = { split ->
                                // 换了分法，系列就不是原来那两个了: 隐藏的系列从头来。选中的那一天还是那一天，留着。
                                for (series in chart.hidden) chart.toggle(series)
                                actions.onTrafficSplit(split)
                            },
                            modifier = Modifier.padding(bottom = Spacing.xs),
                        )
                        DailyBarChart(
                            data = content.chart,
                            unit = ValueUnit.BYTES,
                            series = if (state.trafficSplit == TrafficSplit.GROUND) ChartSeries.ground() else ChartSeries.network(),
                            state = chart,
                            today = state.today,
                            totals = remember(content.total, content.background, text) {
                                text.trafficTotal(content.total) + "\n" + text.trafficBackground(content.background, content.total)
                            },
                        )
                    }
                }
            }
            if (content.recordedSince != null || content.dayBoundary != null) {
                item(key = "traffic-note", contentType = "note") {
                    Column {
                        content.recordedSince?.let { Note(stringResource(R.string.overview_traffic_since_partial, text.time(it, state.today)), inset = !none) }
                        content.dayBoundary?.let { Note(stringResource(R.string.detail_traffic_day_note, text.clock(it)), inset = !none) }
                    }
                }
            }
        }
    }
}

/**
 * 使用时长: 这段时间有几天打开过、一共多久，和每天的柱状图。
 *
 * @param grantOfferedAbove 上面的流量分区已经因为同一项授权（使用情况访问）放了"去设置"。
 *   这里就只说一句"同上"，不再放一个指向同一处的按钮。
 */
internal fun LazyListScope.usageSection(
    state: AppDetailUiState,
    chart: ChartState,
    text: DetailText,
    actions: DetailActions,
    grantOfferedAbove: Boolean,
) {
    item(key = "h-usage", contentType = "heading") { Heading(stringResource(R.string.detail_section_usage)) }
    when (val section = state.usage) {
        SectionUi.Loading -> item(key = "usage-loading", contentType = "skeleton") { SkeletonChart(Modifier.pageWidth().padding(top = Spacing.s)) }
        is SectionUi.Unreadable -> item(key = "usage-unreadable", contentType = "note") {
            Unreadable(
                reason = section.reason,
                needsGrant = R.string.detail_usage_needs_grant,
                unreadable = R.string.unreadable_usage,
                text = text,
                onSetUp = actions.onSetUpUsage,
                sameAsAbove = if (grantOfferedAbove) R.string.detail_same_grant_usage else null,
            )
        }
        is SectionUi.Ready -> {
            val content = section.content
            val totals = content.totals
            item(key = "usage-range", contentType = "chips") {
                SegmentedChoice(
                    options = DAILY_RANGES,
                    modifier = Modifier.pageWidth(),
                    selected = state.usageRange,
                    label = { stringResource(it.label) },
                    tag = { TestTags.rangeChip(TestTags.DETAIL_USAGE, it.name) },
                    onSelect = { range ->
                        chart.reset()
                        chart.select(null)
                        actions.onUsageRange(range)
                    },
                )
            }
            val none = content.chart.isEmpty && totals.serviceMs == 0L
            if (none) {
                item(key = "usage-none", contentType = "text") { Paragraph(stringResource(R.string.detail_usage_none)) }
            } else {
                item(key = "usage", contentType = "bars") {
                    val summary = remember(totals, text) { text.usageSummary(totals) }
                    ChartCard(GroupPosition.ONLY, Modifier.testTag(TestTags.DETAIL_USAGE)) {
                        Text(summary, style = MaterialTheme.typography.titleMedium.tabularNumbers(), fontWeight = FontWeight.SemiBold)
                        totals.lastUsed?.let { last ->
                            Text(
                                stringResource(R.string.detail_usage_last, text.time(last, state.today)),
                                style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (totals.serviceMs > 0) {
                            Text(
                                remember(totals, text) { text.usageService(totals.serviceMs) },
                                style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        DailyBarChart(
                            data = content.chart,
                            unit = ValueUnit.DURATION,
                            series = ChartSeries.usage(),
                            state = chart,
                            today = state.today,
                            totals = summary,
                        )
                    }
                }
            }
            content.recordedSince?.let { since ->
                item(key = "usage-note", contentType = "note") { Note(stringResource(R.string.detail_usage_since, text.time(since, state.today)), inset = !none) }
            }
        }
    }
}

/**
 * 连接记录: 这个应用在以前的抓包里连过的域名和地址，最近连过的在前。
 *
 * - 一条都没有时只放一句说明（要靠抓包才有，去抓一次）和一个去抓包页的按钮，用小字，不占一整屏。
 * - 有记录时先列前几条，下面一行"查看全部"就地展开: 一个应用可能连过上百个地方，全摊开会把下面的分区推得很远。
 * - 每一行各是列表里的一项，展开以后也只画屏幕上看得到的。
 *
 * @param open 现在列的是全部，不只是前几条。
 */
internal fun LazyListScope.connectionsSection(
    connections: AppConnections,
    today: Long,
    open: Boolean,
    text: CaptureText,
    onToggle: () -> Unit,
    onOpenSession: (Long) -> Unit,
    onOpenCapture: () -> Unit,
) {
    item(key = "h-connections", contentType = "heading") { Heading(stringResource(R.string.detail_section_connections)) }
    if (connections.lines.isEmpty()) {
        item(key = "connections", contentType = "note") {
            // 和上面"需要授权"的说明是同一个样子: 一句话，下面一个去处理的按钮。
            Column(modifier = Modifier.pageWidth().padding(vertical = Spacing.xs).testTag(TestTags.DETAIL_CONNECTIONS)) {
                Text(
                    stringResource(R.string.detail_connections_none),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onOpenCapture, modifier = Modifier.heightIn(min = Spacing.touch).testTag(TestTags.DETAIL_CONNECTIONS_GO)) {
                    Text(stringResource(R.string.detail_connections_go))
                }
            }
        }
        return
    }
    item(key = "connections-intro", contentType = "text") { Paragraph(remember(connections.sessions, text) { text.connectionsIntro(connections.sessions) }) }
    val more = connections.more > 0
    val shown = if (open) connections.lines else connections.preview
    // "查看全部"那一行和上面的记录连成一组，所以它也算一行。
    val rows = shown.size + if (more) 1 else 0
    itemsIndexed(
        shown,
        key = { _, line -> "connection:${if (line.addressOnly) "a" else "h"}:${line.name}" },
        contentType = { _, _ -> "connection" },
    ) { index, line ->
        ConnectionRow(line = line, position = GroupPosition.of(index, rows), today = today, text = text, onOpenSession = onOpenSession)
    }
    if (more) {
        item(key = "connections-more", contentType = "more") {
            val state = stringResource(if (open) R.string.detail_state_expanded else R.string.detail_state_collapsed)
            ListRow(
                title = if (open) {
                    stringResource(R.string.detail_connections_show_fewer)
                } else {
                    remember(connections.lines.size, text) { text.showAll(connections.lines.size) }
                },
                position = GroupPosition.LAST,
                modifier = Modifier.testTag(TestTags.DETAIL_CONNECTIONS_MORE).semantics { stateDescription = state },
                trailing = { ExpandIcon(open) },
                onClick = onToggle,
            )
        }
    }
    item(key = "connections-note", contentType = "note") { Note(stringResource(R.string.detail_connections_note)) }
}

/**
 * 连接记录里的一行: 域名（或地址），下面两行是几次连接、收发多少，和最近一次是什么时候、在几次抓包里见过。
 *
 * 点一下去看最近见到它的那次抓包的结果。那次抓包读不出来时没有地方可去，这一行就不能点。
 */
@Composable
private fun ConnectionRow(line: SeenLine, position: GroupPosition, today: Long, text: CaptureText, onOpenSession: (Long) -> Unit) {
    val summary = remember(line, today, text) { text.seenSummary(line, today) }
    // 显示的名字里加了看不见的断行位置，读屏念原来的名字。
    val spoken = remember(line, summary, text) { "${text.seenTitle(line)}\n$summary" }
    val canOpen = line.lastSessionStartedAt != null
    ListRow(
        title = remember(line, text) { text.seenTitle(line, CaptureText.breakable(line.name)) },
        position = position,
        modifier = Modifier.testTag(TestTags.DETAIL_CONNECTION).semantics { contentDescription = spoken },
        summary = summary,
        trailing = if (canOpen) {
            { Icon(AppIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else {
            null
        },
        onClick = if (canOpen) ({ onOpenSession(line.lastSessionId) }) else null,
    )
}

/** 放图的卡片: 和页面上别的分组同样的底色和圆角，里面留一圈边距。 */
@Composable
private fun ChartCard(position: GroupPosition, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    GroupBox(position = position, modifier = modifier.padding(top = if (position == GroupPosition.LAST) 0.dp else Spacing.s)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            content()
        }
    }
}

/**
 * 小字说明: 这些数是怎么来的、为什么可能不全。
 *
 * @param inset 往里缩一格，和上面卡片里的字对齐。上面没有卡片（只有一句话）时不缩，和那句话对齐。
 */
@Composable
private fun Note(text: String, inset: Boolean = true) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall.tabularNumbers(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.pageWidth().padding(horizontal = if (inset) Spacing.l else 0.dp).padding(top = Spacing.s),
    )
}

/**
 * 这一项数据读不到。没授权是用户能解决的: 说清楚授权以后能看到什么，给一个去引导的入口。
 * 别的原因（系统不支持、调用失败）没有可点的，写明原因。
 *
 * @param sameAsAbove 紧挨着的上一个分区已经为同一项授权放了入口时，这里改写的那一句（"同上，需要……"）。
 *   同一屏上两个按钮通向同一处，会让人以为要设置两样东西。
 */
@Composable
private fun Unreadable(
    reason: Reading.Reason,
    @StringRes needsGrant: Int,
    @StringRes unreadable: Int,
    text: DetailText,
    onSetUp: () -> Unit,
    @StringRes sameAsAbove: Int? = null,
) {
    Column(modifier = Modifier.pageWidth().padding(vertical = Spacing.xs)) {
        if (reason == Reading.Reason.NOT_GRANTED) {
            Text(
                stringResource(sameAsAbove ?: needsGrant),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (sameAsAbove == null) TextButton(onClick = onSetUp) { Text(stringResource(R.string.grant_set_up)) }
        } else {
            UnreadableNote(text = stringResource(unreadable, text.reason(reason)))
        }
    }
}
