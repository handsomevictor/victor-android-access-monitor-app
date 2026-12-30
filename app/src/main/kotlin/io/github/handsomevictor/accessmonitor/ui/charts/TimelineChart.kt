package io.github.handsomevictor.accessmonitor.ui.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.chart.AxisLabels
import io.github.handsomevictor.accessmonitor.core.chart.PlacedLabel
import io.github.handsomevictor.accessmonitor.core.chart.TimeTick
import io.github.handsomevictor.accessmonitor.core.chart.TimeTicks
import io.github.handsomevictor.accessmonitor.core.chart.TimeWindow
import io.github.handsomevictor.accessmonitor.core.chart.Timeline
import io.github.handsomevictor.accessmonitor.core.chart.TimelineData
import io.github.handsomevictor.accessmonitor.core.chart.TimelineMark
import io.github.handsomevictor.accessmonitor.core.chart.TimelineRow
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.apps.label
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import io.github.handsomevictor.accessmonitor.ui.theme.tabularNumbers
import java.time.ZoneId
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 访问时间线: 横轴是时间，每类数据一行，每次访问一个标记。
 *
 * - 前台的访问是空心圆，画在一行的上半边；后台的访问是实心菱形，画在下半边。形状、颜色、位置三样都不同，
 *   所以同一时刻前台后台都有访问时两个标记不会叠在一起，分不清颜色时也认得出。
 *   两种各有一条细线托着；一行里没有的那一种不画线。
 * - 有时长的访问从标记往后拖出一段线。
 * - 点一个标记，它的时间和内容写在图下面的那一行；点空白的地方取消。
 * - 双指、上面的按钮都能缩放；放大以后横着拖；双击或者点"还原"回到整段。
 * - 图例上点一下隐藏或者显示一种访问。
 *
 * 这里只画算好了的 [data]，不做整理（那在页面的状态里、在后台线程上做）。
 *
 * @param today 今天是哪一天（从 1970-01-01 起的第几天，按手机的时区）。点一个标记以后写的时间按离它多远来写。
 * @param opLabel 操作的名称怎么写。
 */
@Composable
fun TimelineChart(
    data: TimelineData,
    state: ChartState,
    today: Long,
    opLabel: (String) -> String,
    modifier: Modifier = Modifier,
) {
    val resources = LocalResources.current
    val text = remember(resources) { ChartText(resources) }
    val series = ChartSeries.timeline()
    val full = data.window
    val visible = state.visible(full, MIN_SPAN)
    val selection = state.selection
    val selected = remember(data, selection) { selection?.let { find(data, it) } }
    val density = LocalDensity.current
    val geometry = remember(data.rows.size) { RowGeometry(data.rows.size) }
    val reach = with(density) { TapReach.toPx() }
    val inset = with(density) { TrackInset.toPx() }
    val trackHeight = with(density) { TrackHeight.toPx() }

    val gestures = ChartGestures(
        zoomed = { state.window != null },
        onTap = { position, _ ->
            val index = geometry.rowAt(position.y)
            state.select(
                if (index < 0) {
                    null
                } else {
                    // 点在这一行轨道的下半边，先找后台的标记。
                    val lower = position.y > geometry.bottom[index] - trackHeight / 2
                    hit(data.rows[index], visible, state.hidden, position.x, geometry.width, inset, reach, lower)
                },
            )
        },
        // 双击的第一下已经被当成"点一下"处理过了（可能选中了什么）: 还原的时候一起清掉，不留下一个没想选的。
        onDoubleTap = {
            state.reset()
            state.select(null)
        },
        onZoom = { factor, focus -> state.zoom(full, MIN_SPAN, factor.toDouble(), focus.toDouble()) },
        // 手指往右拖，看到的是更早的时间。
        onPan = { fraction -> state.pan(full, MIN_SPAN, -(fraction * visible.span).toLong()) },
    )

    Column(modifier = modifier.testTag(TestTags.CHART_TIMELINE)) {
        ChartToolbar(
            caption = remember(visible, text) { text.caption(visible) },
            zoomed = visible != full,
            canZoomIn = state.canZoomIn(full, MIN_SPAN),
            // 有选中的标记就围着它放大，没有就往最近的那一头放大: 最近的最值得看，不用手势也到得了。
            onZoomIn = { state.zoom(full, MIN_SPAN, ZOOM_STEP, selected?.let { visible.fraction(it.time).toDouble() } ?: LATEST) },
            onZoomOut = { state.zoom(full, MIN_SPAN, 1 / ZOOM_STEP, CENTRE) },
            onReset = state::reset,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .chartGestures(gestures)
                .semantics {
                    contentDescription = text.timelineSummary(visible, data.rows) { resources.getString(it.category.label) }
                }
                .testTag(TestTags.CHART_CANVAS),
        ) {
            data.rows.forEachIndexed { index, row ->
                key(row.category) {
                    TimelineRowView(
                        row = row,
                        visible = visible,
                        hidden = state.hidden,
                        selected = selected?.takeIf { selection?.row == row.category.ordinal },
                        series = series,
                        text = text,
                        today = today,
                        opLabel = opLabel,
                        onSelect = { mark -> state.select(ChartSelection(row.category.ordinal, mark.time, mark.series)) },
                        modifier = Modifier.onPlaced { coordinates ->
                            val top = coordinates.positionInParent().y
                            geometry.top[index] = top
                            geometry.bottom[index] = top + coordinates.size.height
                            geometry.width = coordinates.size.width.toFloat()
                        },
                    )
                }
            }
            TimeAxis(visible = visible, text = text)
        }
        ChartReadout(
            reading = remember(selected, today, text, opLabel) { selected?.let { text.access(it, today, opLabel) } },
            hint = stringResource(R.string.chart_hint_timeline),
            modifier = Modifier.padding(top = Spacing.s),
        )
        ChartLegend(series = series, hidden = state.hidden, onToggle = state::toggle)
    }
}

/** 每一行摆在图里的什么位置（像素）。只在点的时候查；它不是状态，改它不会引起重画。 */
private class RowGeometry(count: Int) {
    val top = FloatArray(count)
    val bottom = FloatArray(count)
    var width = 0f

    /** [y] 落在第几行。不在任何一行里时是 -1。 */
    fun rowAt(y: Float): Int {
        for (index in top.indices) if (y >= top[index] && y < bottom[index]) return index
        return -1
    }
}

/** 选中的是哪个标记。数据刷新以后它可能不在了，那就是没有选中。 */
private fun find(data: TimelineData, selection: ChartSelection): TimelineMark? =
    data.rows.firstOrNull { it.category.ordinal == selection.row }
        ?.marks?.firstOrNull { it.time == selection.time && it.series == selection.series }

/**
 * 点在一行的 [x]（像素）上时选中哪个标记。
 *
 * 点在上半边先找前台的，点在下半边先找后台的；那一边没有够近的，再不分前后台找最近的: 手指没点准也选得到。
 */
private fun hit(
    row: TimelineRow,
    visible: TimeWindow,
    hidden: Set<Int>,
    x: Float,
    width: Float,
    inset: Float,
    reach: Float,
    preferBackground: Boolean,
): ChartSelection? {
    val span = width - inset * 2
    if (span <= 0f) return null
    val at = (x - inset) / span
    val other = if (preferBackground) Timeline.FOREGROUND else Timeline.BACKGROUND
    var index = Timeline.hit(row.marks, visible, hidden + other, at, reach / span)
    if (index < 0) index = Timeline.hit(row.marks, visible, hidden, at, reach / span)
    return if (index < 0) null else row.marks[index].let { ChartSelection(row.category.ordinal, it.time, it.series) }
}

/** 时间线上的一行: 上面是哪类数据，下面是轨道。 */
@Composable
private fun TimelineRowView(
    row: TimelineRow,
    visible: TimeWindow,
    hidden: Set<Int>,
    selected: TimelineMark?,
    series: List<SeriesStyle>,
    text: ChartText,
    today: Long,
    opLabel: (String) -> String,
    onSelect: (TimelineMark) -> Unit,
    modifier: Modifier = Modifier,
) {
    val category = stringResource(row.category.label)
    val line = MaterialTheme.colorScheme.outlineVariant
    val ring = MaterialTheme.colorScheme.onSurface
    val backdrop = MaterialTheme.colorScheme.surfaceContainerLow
    val path = remember { Path() }
    Column(modifier = modifier.fillMaxWidth().padding(top = Spacing.s)) {
        // 只写是哪类数据，不写次数: 一个标记是"某次检查时看到的最近一次访问"，数出来的不是访问的次数。
        Text(text = category, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        Box(modifier = Modifier.fillMaxWidth().height(TrackHeight)) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val inset = TrackInset.toPx()
                val span = size.width - inset * 2
                val radius = MarkRadius.toPx()
                val stroke = Stroke(MarkStroke.toPx())
                val upper = size.height * UPPER_LANE
                val lower = size.height * LOWER_LANE
                val hair = 1.dp.toPx()
                // 两条细线: 上面一条是前台的，下面一条是后台的。
                // 这一行里没有（或者在图例里隐藏了）的那一种不画线: 一条上面什么都没有的线，看着像漏了数据。
                if (row.foreground > 0 && Timeline.FOREGROUND !in hidden) drawLine(line, Offset(0f, upper), Offset(size.width, upper), hair)
                if (row.background > 0 && Timeline.BACKGROUND !in hidden) drawLine(line, Offset(0f, lower), Offset(size.width, lower), hair)
                clipRect {
                    val marks = row.marks
                    for (index in marks.indices) {
                        val mark = marks[index]
                        if (mark.series in hidden || !visible.overlaps(mark.time, mark.end)) continue
                        val style = series[mark.series]
                        val y = if (mark.background) lower else upper
                        val x = inset + span * visible.fraction(mark.time)
                        if (mark.end > mark.time) {
                            val end = (inset + span * visible.fraction(mark.end)).coerceAtMost(size.width)
                            // 比标记本身长不了多少的不画: 只从标记边上露出一个小尖，看着像画错了。放大以后够长了再画。
                            if (end - x >= radius * 2) {
                                drawLine(style.color, Offset(x.coerceAtLeast(0f), y), Offset(end, y), SegmentWidth.toPx(), StrokeCap.Round)
                            }
                        }
                        drawMark(style, Offset(x, y), radius, stroke, path, backdrop)
                        if (mark == selected) {
                            drawCircle(ring, radius + SelectionGap.toPx(), Offset(x, y), style = stroke)
                        }
                    }
                }
            }
            MarkNodes(row = row, visible = visible, hidden = hidden, text = text, today = today, opLabel = opLabel, onSelect = onSelect, modifier = Modifier.matchParentSize())
        }
    }
}

/**
 * 轨道上面盖着的一层看不见的节点，每个标记一个: 读屏时可以一个一个地听、选中，测试也靠它找到标记。
 *
 * 看得见的标记太多时（没放大的 30 天）不放: 那时一个一个听没有意义，整张图的摘要已经说了各有几次，放大以后就有了。
 */
@Composable
private fun MarkNodes(
    row: TimelineRow,
    visible: TimeWindow,
    hidden: Set<Int>,
    text: ChartText,
    today: Long,
    opLabel: (String) -> String,
    onSelect: (TimelineMark) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shown = remember(row, visible, hidden) {
        row.marks.filter { it.series !in hidden && it.time in visible }.takeIf { it.size <= MAX_NODES }.orEmpty()
    }
    Layout(
        modifier = modifier,
        content = {
            for (mark in shown) {
                key(mark.time, mark.series) {
                    Box(
                        Modifier
                            .semantics {
                                contentDescription = text.access(mark, today, opLabel)
                                role = Role.Button
                                onClick {
                                    onSelect(mark)
                                    true
                                }
                            }
                            .testTag(TestTags.CHART_MARK),
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val node = TapReach.roundToPx() * 2
        val inset = TrackInset.toPx()
        val placeables = measurables.map { it.measure(Constraints.fixed(node, height / 2)) }
        layout(width, height) {
            placeables.forEachIndexed { index, placeable ->
                val mark = shown[index]
                val x = inset + (width - inset * 2) * visible.fraction(mark.time)
                // 以标记为中心。靠边的会伸到轨道外面一点，不往里挪: 挪了以后节点的中心就不是标记了。
                placeable.place((x - node / 2f).roundToInt(), if (mark.background) height / 2 else 0)
            }
        }
    }
}

/**
 * 时间轴: 一排刻度和下面的字。
 *
 * 字放不下时少画几个（字体放大到 200% 时一个标签可能有几厘米宽），不缩小、不截断、不重叠。
 */
@Composable
private fun TimeAxis(visible: TimeWindow, text: ChartText) {
    val measurer = rememberTextMeasurer(cacheSize = AXIS_CACHE)
    val style = MaterialTheme.typography.labelSmall.tabularNumbers().copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val line = MaterialTheme.colorScheme.outlineVariant
    val zone = remember { ZoneId.systemDefault() }
    val height = with(LocalDensity.current) { style.lineHeight.toDp() } + TickLength + Spacing.xs
    Spacer(
        modifier = Modifier.fillMaxWidth().height(height).drawWithCache {
            val inset = TrackInset.toPx()
            val span = size.width - inset * 2
            val gap = Spacing.m.toPx()
            val date = measurer.measure(text.date(SAMPLE_DAY), style).size.width
            val clock = measurer.measure(text.clock(SAMPLE_TIME), style).size.width
            // 按小时的刻度里两种标签都有（零点写日期），按宽的那种算；按天的只有日期。
            var hours = floor(span / (maxOf(date, clock) + gap)).toInt().coerceAtLeast(1)
            var days = floor(span / (date + gap)).toInt().coerceAtLeast(1)
            var ticks = emptyList<TimeTick>()
            var layouts = emptyList<TextLayoutResult>()
            var centres = emptyList<Float>()
            var placed = emptyList<PlacedLabel>()
            // 估出来的个数只是大概: 靠边的标签要往里挪，可能把旁边的挤掉，剩下的间隔就不一样了。
            // 有挤掉的就少要一个再排，直到排出来的每个都画得下；最多减到只要一个。
            for (attempt in 0 until maxOf(hours, days)) {
                ticks = TimeTicks.pick(visible, zone, hours, days)
                layouts = ticks.map { measurer.measure(text.tick(it), style) }
                centres = ticks.map { inset + span * visible.fraction(it.time) }
                placed = AxisLabels.place(centres, layouts.map { it.size.width.toFloat() }, 0f, size.width, gap)
                if (placed.size == ticks.size) break
                hours = (hours - 1).coerceAtLeast(1)
                days = (days - 1).coerceAtLeast(1)
            }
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

/** 最多放大到看一个小时: 访问的时间是推断出来的，再细没有意义。 */
private const val MIN_SPAN = TimeBuckets.HOUR

/** 点一次放大或缩小按钮变几倍。 */
internal const val ZOOM_STEP = 2.0
internal const val CENTRE = 0.5
internal const val LATEST = 1.0

/** 一行里最多给多少个标记放读屏用的节点。 */
private const val MAX_NODES = 40
private const val AXIS_CACHE = 32

/** 前台的那条线在轨道的多高，后台的那条在多高。 */
private const val UPPER_LANE = 0.3f
private const val LOWER_LANE = 0.7f

/** 估标签宽度用的样本: 两位数的月和日，两位数的小时和分钟。 */
private const val SAMPLE_DAY = 11_319L
private const val SAMPLE_TIME = 11_319L * TimeBuckets.DAY + 22 * TimeBuckets.HOUR + 48 * TimeBuckets.MINUTE

private val TrackHeight = 44.dp

/** 轨道两头留的空: 正好在范围两头的标记不会被切掉一半。 */
private val TrackInset = 10.dp
private val MarkRadius = 6.dp
private val SegmentWidth = 4.dp
private val SelectionGap = 4.dp
private val TickLength = 4.dp

/** 手指离标记多远以内算点中: 一共 48dp 宽，够一个指尖。 */
private val TapReach = 24.dp
