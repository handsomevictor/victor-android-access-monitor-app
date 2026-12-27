package io.github.handsomevictor.accessmonitor.ui.detail

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.chart.ChartRange
import io.github.handsomevictor.accessmonitor.core.chart.TrafficSplit
import io.github.handsomevictor.accessmonitor.core.chart.ValueUnit
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.charts.ChartSeries
import io.github.handsomevictor.accessmonitor.ui.charts.ChartState
import io.github.handsomevictor.accessmonitor.ui.charts.DailyBarChart
import io.github.handsomevictor.accessmonitor.ui.charts.MiniBar
import io.github.handsomevictor.accessmonitor.ui.charts.TimelineChart
import io.github.handsomevictor.accessmonitor.ui.components.GroupBox
import io.github.handsomevictor.accessmonitor.ui.components.GroupPosition
import io.github.handsomevictor.accessmonitor.ui.components.UnreadableNote
import io.github.handsomevictor.accessmonitor.ui.components.pageWidth
import io.github.handsomevictor.accessmonitor.ui.components.scaledIconSize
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
        SectionUi.Loading -> item(key = "timeline-loading", contentType = "text") { Paragraph(stringResource(R.string.loading)) }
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
                Chips(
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
                        TimelineChart(data = content.data, state = chart, opLabel = remember(text) { text::op })
                    }
                }
            }
            item(key = "timeline-note", contentType = "note") {
                Column {
                    // 没有图的时候不说"每个标记": 说检查是怎么做的，"没有记录到"不等于"没有访问过"。
                    Note(stringResource(if (empty) R.string.detail_timeline_none_note else R.string.detail_timeline_note), inset = !empty)
                    content.recordedSince?.let { Note(stringResource(R.string.detail_timeline_since, text.time(it)), inset = !empty) }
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
        SectionUi.Loading -> item(key = "traffic-loading", contentType = "text") { Paragraph(stringResource(R.string.loading)) }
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
                    Chips(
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
                        Chips(
                            options = SPLITS,
                            selected = state.trafficSplit,
                            label = { stringResource(it.label) },
                            tag = { TestTags.SPLIT_CHIP + it.name },
                            onSelect = { split ->
                                // 换了分法，系列就不是原来那两个了: 隐藏的系列从头来。选中的那一天还是那一天，留着。
                                for (series in chart.hidden) chart.toggle(series)
                                actions.onTrafficSplit(split)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        DailyBarChart(
                            data = content.chart,
                            unit = ValueUnit.BYTES,
                            series = if (state.trafficSplit == TrafficSplit.GROUND) ChartSeries.ground() else ChartSeries.network(),
                            state = chart,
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
                        content.recordedSince?.let { Note(stringResource(R.string.overview_traffic_since_partial, text.time(it)), inset = !none) }
                        content.dayBoundary?.let { Note(stringResource(R.string.detail_traffic_day_note, text.clock(it)), inset = !none) }
                    }
                }
            }
        }
    }
}

/** 使用时长: 这段时间有几天打开过、一共多久，和每天的柱状图。 */
internal fun LazyListScope.usageSection(state: AppDetailUiState, chart: ChartState, text: DetailText, actions: DetailActions) {
    item(key = "h-usage", contentType = "heading") { Heading(stringResource(R.string.detail_section_usage)) }
    when (val section = state.usage) {
        SectionUi.Loading -> item(key = "usage-loading", contentType = "text") { Paragraph(stringResource(R.string.loading)) }
        is SectionUi.Unreadable -> item(key = "usage-unreadable", contentType = "note") {
            Unreadable(
                reason = section.reason,
                needsGrant = R.string.detail_usage_needs_grant,
                unreadable = R.string.unreadable_usage,
                text = text,
                onSetUp = actions.onSetUpUsage,
            )
        }
        is SectionUi.Ready -> {
            val content = section.content
            val totals = content.totals
            item(key = "usage-range", contentType = "chips") {
                Chips(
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
                                stringResource(R.string.detail_usage_last, text.time(last)),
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
                            totals = summary,
                        )
                    }
                }
            }
            content.recordedSince?.let { since ->
                item(key = "usage-note", contentType = "note") { Note(stringResource(R.string.detail_usage_since, text.time(since)), inset = !none) }
            }
        }
    }
}

/** 连接记录: 要靠抓包才有，现在只放一句说明，用小字，不占一整屏。 */
internal fun LazyListScope.connectionsSection() {
    item(key = "h-connections", contentType = "heading") { Heading(stringResource(R.string.detail_section_connections)) }
    item(key = "connections", contentType = "note") {
        Column(modifier = Modifier.testTag(TestTags.DETAIL_CONNECTIONS)) {
            Note(stringResource(R.string.detail_connections_later), inset = false)
        }
    }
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
 */
@Composable
private fun Unreadable(reason: Reading.Reason, @StringRes needsGrant: Int, @StringRes unreadable: Int, text: DetailText, onSetUp: () -> Unit) {
    Column(modifier = Modifier.pageWidth().padding(vertical = Spacing.xs)) {
        if (reason == Reading.Reason.NOT_GRANTED) {
            Text(
                stringResource(needsGrant),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onSetUp) { Text(stringResource(R.string.grant_set_up)) }
        } else {
            UnreadableNote(text = stringResource(unreadable, text.reason(reason)))
        }
    }
}

/** 一排单选的按钮（范围，或者流量怎么分）。选中的带一个勾: 不只靠底色区分。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    tag: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        for (option in options) {
            FilterChip(
                selected = option == selected,
                onClick = { onSelect(option) },
                label = { Text(label(option)) },
                leadingIcon = if (option == selected) {
                    { Icon(AppIcons.Check, contentDescription = null, modifier = Modifier.size(scaledIconSize(ChipIconSize))) }
                } else {
                    null
                },
                modifier = Modifier.testTag(tag(option)),
            )
        }
    }
}

private val ChipIconSize = 18.dp
