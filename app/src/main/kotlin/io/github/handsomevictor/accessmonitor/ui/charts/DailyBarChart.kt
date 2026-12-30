package io.github.handsomevictor.accessmonitor.ui.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.chart.AxisLabels
import io.github.handsomevictor.accessmonitor.core.chart.Bar
import io.github.handsomevictor.accessmonitor.core.chart.BarChartData
import io.github.handsomevictor.accessmonitor.core.chart.BarCharts
import io.github.handsomevictor.accessmonitor.core.chart.BarPlot
import io.github.handsomevictor.accessmonitor.core.chart.ValueUnit
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import io.github.handsomevictor.accessmonitor.ui.theme.tabularNumbers
import kotlin.math.roundToInt

/**
 * 按天的柱状图: 一天一根柱，几个系列从下往上叠（后台和前台，或者移动网络和 Wi-Fi；使用时长只有一个系列）。
 *
 * - 竖轴只有三条刻度线（0、一半、最上面），取念得出来的整数，带单位。
 * - 没有记录的那几天铺一层底色，不画成 0: "不知道"和"没有"不是一回事。
 * - 点一根柱（点它那一列的哪里都行，柱很矮时也点得到），那一天的数写在图下面；再点一下取消。
 * - 双指、上面的按钮都能缩放；放大以后横着拖；双击或者点"还原"回到整段。放大以后竖轴按看得见的柱重新定。
 * - 图例上点一下隐藏或者显示一个系列。
 *
 * 这里只画算好了的 [data]。"现在看的这几天里每根柱多高"是几十个数的事，在这里现算。
 *
 * @param series 每个系列长什么样，和 [BarChartData.seriesCount] 一一对应。
 * @param totals 读屏时念的合计（页面上已经写着的那一句）。
 * @param today 今天是哪一天（从 1970-01-01 起的第几天，按手机的时区）。点一根柱以后，今天和昨天写成"今天""昨天"。
 */
@Composable
fun DailyBarChart(
    data: BarChartData,
    unit: ValueUnit,
    series: List<SeriesStyle>,
    state: ChartState,
    totals: String,
    today: Long,
    modifier: Modifier = Modifier,
) {
    val resources = LocalResources.current
    val text = remember(resources) { ChartText(resources) }
    val full = data.window
    val minSpan = minOf(MIN_DAYS * TimeBuckets.DAY, full.span)
    val visible = state.visible(full, minSpan)
    val hidden = state.hidden
    val plot = remember(data, visible, hidden, unit) { BarCharts.plot(data, visible, hidden, unit) }
    val selection = state.selection
    val selected = remember(data, selection) { selection?.let { chosen -> data.bars.indexOfFirst { it.start == chosen.time } } ?: -1 }
    val labels = series.map { stringResource(it.label) }
    val firstDay = plot.bars.firstOrNull()?.let { data.bars[it.index].day } ?: 0
    val lastDay = plot.bars.lastOrNull()?.let { data.bars[it.index].day } ?: 0

    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = LABEL_CACHE)
    val labelStyle = MaterialTheme.typography.labelSmall.tabularNumbers().copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    // 竖轴上的字先量好: 左边要留多宽由最宽的那个决定。
    val axisLayouts = remember(plot.axis, unit, text, labelStyle, density) {
        plot.axis.ticks.map { measurer.measure(text.axis(unit, it), labelStyle) }
    }
    val gutter = with(density) { axisLayouts.maxOf { it.size.width }.toDp() } + Spacing.s

    val gestures = ChartGestures(
        zoomed = { state.window != null },
        onTap = { position, size ->
            val index = if (size.width > 0) BarCharts.hit(data, visible, position.x / size.width) else -1
            // 点已经选中的那一天是取消；每个位置上都有一天，没有"空白的地方"可点。
            state.select(if (index < 0 || index == selected) null else ChartSelection(0, data.bars[index].start))
        },
        // 双击的第一下已经被当成"点一下"处理过了（可能选中了什么）: 还原的时候一起清掉，不留下一个没想选的。
        onDoubleTap = {
            state.reset()
            state.select(null)
        },
        onZoom = { factor, focus -> state.zoom(full, minSpan, factor.toDouble(), focus.toDouble()) },
        onPan = { fraction -> state.pan(full, minSpan, -(fraction * visible.span).toLong()) },
    )

    Column(modifier = modifier.testTag(TestTags.CHART_BARS)) {
        ChartToolbar(
            caption = remember(firstDay, lastDay, text) { text.caption(firstDay, lastDay) },
            zoomed = visible != full,
            canZoomIn = state.canZoomIn(full, minSpan),
            onZoomIn = {
                val focus = if (selected >= 0) visible.fraction((data.bars[selected].start + data.bars[selected].end) / 2).toDouble() else LATEST
                state.zoom(full, minSpan, ZOOM_STEP, focus)
            },
            onZoomOut = { state.zoom(full, minSpan, 1 / ZOOM_STEP, CENTRE) },
            onReset = state::reset,
        )
        Row(modifier = Modifier.fillMaxWidth().height(PlotHeight)) {
            Canvas(modifier = Modifier.width(gutter).fillMaxHeight()) {
                val top = PlotTop.toPx()
                val height = size.height - top
                axisLayouts.forEachIndexed { index, layout ->
                    val y = top + height * (1f - index / (axisLayouts.size - 1f))
                    val labelTop = (y - layout.size.height / 2f).coerceIn(0f, size.height - layout.size.height)
                    drawText(layout, topLeft = Offset(size.width - Spacing.s.toPx() - layout.size.width, labelTop))
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .chartGestures(gestures)
                    .semantics { contentDescription = text.barsSummary(firstDay, lastDay, totals) }
                    .testTag(TestTags.CHART_CANVAS),
            ) {
                Bars(plot = plot, series = series, selected = selected, modifier = Modifier.matchParentSize())
                BarNodes(
                    data = data,
                    plot = plot,
                    describe = { bar -> text.bar(bar, today, unit, labels) },
                    onSelect = { bar -> state.select(ChartSelection(0, bar.start)) },
                    modifier = Modifier.matchParentSize(),
                )
            }
        }
        DayAxis(data = data, plot = plot, text = text, modifier = Modifier.padding(start = gutter))
        ChartReadout(
            reading = remember(data, selected, today, unit, labels, text) { data.bars.getOrNull(selected)?.let { text.bar(it, today, unit, labels) } },
            hint = stringResource(R.string.chart_hint_bars),
            modifier = Modifier.padding(top = Spacing.s),
        )
        ChartLegend(
            series = series,
            hidden = hidden,
            onToggle = state::toggle,
            extra = if (data.bars.any { !it.known }) {
                { LegendNote(color = MaterialTheme.colorScheme.surfaceContainerHighest, text = stringResource(R.string.chart_legend_no_record)) }
            } else {
                null
            },
        )
    }
}

/** 画柱子的那一块: 三条刻度线、没有记录的底色、选中那一天的底色、每根柱。 */
@Composable
private fun Bars(plot: BarPlot, series: List<SeriesStyle>, selected: Int, modifier: Modifier = Modifier) {
    val grid = MaterialTheme.colorScheme.outlineVariant
    val unknown = MaterialTheme.colorScheme.surfaceContainerHighest
    // 选中那一天的底色用主色调的淡色: "没有记录"的底色是灰的，两种不能看着一样。
    val highlight = MaterialTheme.colorScheme.primary.copy(alpha = HIGHLIGHT_ALPHA)
    val ring = MaterialTheme.colorScheme.onSurface
    Canvas(modifier = modifier) {
        val top = PlotTop.toPx()
        val height = size.height - top
        val hair = 1.dp.toPx()
        val ticks = plot.axis.ticks.size
        for (index in 0 until ticks) {
            val y = top + height * (1f - index / (ticks - 1f))
            drawLine(grid, Offset(0f, y), Offset(size.width, y), hair)
        }
        val stroke = Stroke(BarStroke.toPx())
        val least = MinSegment.toPx()
        val widest = MaxBarWidth.toPx()
        val axisTop = plot.axis.top.toFloat()
        clipRect {
            val bars = plot.bars
            for (i in bars.indices) {
                val bar = bars[i]
                val left = size.width * bar.from
                val slot = size.width * (bar.to - bar.from)
                // 多画一个像素盖住下一格的边: 一格一格的宽度不是整数，挨着画会在中间留下细缝。
                if (!bar.known) drawRect(unknown, Offset(left, top), Size(slot + 1f, height))
                if (bar.index == selected) drawRect(highlight, Offset(left, 0f), Size(slot, size.height))
                val width = (slot * BAR_FILL).coerceIn(1f, widest)
                val x = left + (slot - width) / 2
                var bottom = size.height
                val segments = bar.segments
                for (j in segments.indices) {
                    val segment = segments[j]
                    // 再少也画出一点: 有数的一天不能看起来是空的。
                    val tall = (height * ((segment.to - segment.from) / axisTop)).coerceAtLeast(least)
                    drawBlock(series[segment.series], Offset(x, bottom - tall), Size(width, tall), stroke)
                    bottom -= tall
                }
                if (bar.index == selected && segments.isNotEmpty()) {
                    drawRect(ring, Offset(x - hair, bottom - hair), Size(width + hair * 2, size.height - bottom + hair), style = Stroke(hair))
                }
            }
        }
    }
}

/** 柱子上面盖着的一层看不见的节点，每天一个: 读屏时可以一天一天地听、选中，测试也靠它找到某一天。 */
@Composable
private fun BarNodes(data: BarChartData, plot: BarPlot, describe: (Bar) -> String, onSelect: (Bar) -> Unit, modifier: Modifier = Modifier) {
    Layout(
        modifier = modifier,
        content = {
            for (placed in plot.bars) {
                val bar = data.bars[placed.index]
                key(bar.start) {
                    Box(
                        Modifier
                            .semantics {
                                contentDescription = describe(bar)
                                role = Role.Button
                                onClick {
                                    onSelect(bar)
                                    true
                                }
                            }
                            .testTag(TestTags.CHART_BAR),
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        // 只露出一半的那一天，节点也只占露出来的那一半: 它的中心一定落在这一天里。
        val lefts = plot.bars.map { (width * it.from.coerceIn(0f, 1f)).roundToInt() }
        val rights = plot.bars.map { (width * it.to.coerceIn(0f, 1f)).roundToInt() }
        val placeables = measurables.mapIndexed { index, measurable ->
            measurable.measure(Constraints.fixed((rights[index] - lefts[index]).coerceAtLeast(1), height))
        }
        layout(width, height) {
            placeables.forEachIndexed { index, placeable -> placeable.place(lefts[index], 0) }
        }
    }
}

/** 横轴: 每根柱下面是它的日期。放不下时隔几天写一个，隔的天数都一样，从最近的那一天往前数。 */
@Composable
private fun DayAxis(data: BarChartData, plot: BarPlot, text: ChartText, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer(cacheSize = LABEL_CACHE)
    val style = MaterialTheme.typography.labelSmall.tabularNumbers().copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val line = MaterialTheme.colorScheme.outlineVariant
    val height = with(LocalDensity.current) { style.lineHeight.toDp() } + TickLength + Spacing.xs
    Spacer(
        modifier = modifier.fillMaxWidth().height(height).drawWithCache {
            val bars = plot.bars
            val gap = Spacing.m.toPx()
            val layouts = bars.map { measurer.measure(text.date(data.bars[it.index].day), style) }
            val centres = bars.map { size.width * (it.from + it.to) / 2 }
            // 从最近的那一天数起（它滚到看不见的地方了也一样）: 拖动的时候标着的还是那几天。
            val anchor = if (bars.isEmpty()) 0 else bars.lastIndex + (data.bars.lastIndex - bars.last().index)
            val placed = AxisLabels.even(centres, layouts.map { it.size.width.toFloat() }, 0f, size.width, gap, anchor)
            val tick = TickLength.toPx()
            val hair = 1.dp.toPx()
            onDrawBehind {
                for (label in placed) {
                    val x = centres[label.index]
                    drawLine(line, Offset(x, 0f), Offset(x, tick), hair)
                    drawText(layouts[label.index], topLeft = Offset(label.left, tick + Spacing.xs.toPx()))
                }
            }
        },
    )
}

/** 最多放大到看 3 天: 再少就不是"按天比较"了。 */
private const val MIN_DAYS = 3L
private const val LABEL_CACHE = 48

/** 柱子占它那一格宽度的多少，剩下的是柱和柱之间的空。 */
private const val BAR_FILL = 0.7f
private const val HIGHLIGHT_ALPHA = 0.16f


private val PlotHeight = 168.dp

/** 最上面的刻度线上方留的空: 竖轴最上面那个字的上半截画在这里。 */
private val PlotTop = 10.dp
private val BarStroke = 1.5.dp
private val MinSegment = 2.dp
private val MaxBarWidth = 28.dp
private val TickLength = 4.dp
