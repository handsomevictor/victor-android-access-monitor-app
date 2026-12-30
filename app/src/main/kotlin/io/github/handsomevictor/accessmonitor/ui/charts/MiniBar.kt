package io.github.handsomevictor.accessmonitor.ui.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.chart.ValueUnit
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.theme.AppTheme
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import kotlin.math.roundToInt

/**
 * 小比例条: 一条横条分成几段，每段的长度是它占全部的多少。
 *
 * - 每一段的样子和图例里的一样（一个实心，一个空心）。
 * - 点一段，它是多少、占百分之几写在下面；点别处取消。
 * - 图例上点一下隐藏或者显示一段。隐藏的那一段留着它的位置（露出底色），别的段不会因此变长: 长度的意思不变。
 *
 * @param values 每一段的数值，和 [series] 一一对应。负数当成 0。
 */
@Composable
fun MiniBar(
    values: List<Long>,
    series: List<SeriesStyle>,
    state: ChartState,
    modifier: Modifier = Modifier,
    unit: ValueUnit = ValueUnit.BYTES,
) {
    val resources = LocalResources.current
    val text = remember(resources) { ChartText(resources) }
    val labels = series.map { stringResource(it.label) }
    val layout = remember(values) { ShareLayout(values) }
    val hidden = state.hidden
    val selected = state.selection?.series?.takeIf { it in values.indices && it !in hidden } ?: -1
    val describe: (Int) -> String = { index -> text.share(labels[index], values[index].coerceAtLeast(0), layout.total, unit) }

    val gestures = ChartGestures(
        zoomed = { false },
        onTap = { position, size ->
            val index = if (size.width > 0) layout.segmentAt(position.x / size.width) else -1
            state.select(if (index < 0 || index in hidden) null else ChartSelection(0, index.toLong(), index))
        },
    )
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val ring = MaterialTheme.colorScheme.onSurface

    Column(modifier = modifier.testTag(TestTags.CHART_MINI)) {
        // 条本身很细，点的范围往上下各放宽到 48dp 高。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = Spacing.touch)
                .chartGestures(gestures)
                .semantics { contentDescription = text.shareSummary(values.indices.joinToString("\n") { describe(it) }) }
                .testTag(TestTags.CHART_CANVAS),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxWidth().height(MiniBarHeight).clip(RoundedCornerShape(percent = 50))) {
                drawRect(track)
                val stroke = Stroke(MiniStroke.toPx())
                for (index in values.indices) {
                    if (index in hidden || layout.end[index] <= layout.start[index]) continue
                    val left = size.width * layout.start[index]
                    val width = size.width * (layout.end[index] - layout.start[index])
                    drawBlock(series[index], Offset(left, 0f), Size(width, size.height), stroke)
                    if (index == selected) drawRect(ring, Offset(left, 0f), Size(width, size.height), style = Stroke(SelectedStroke.toPx()))
                }
            }
            SegmentNodes(
                layout = layout,
                hidden = hidden,
                describe = describe,
                onSelect = { index -> state.select(ChartSelection(0, index.toLong(), index)) },
                modifier = Modifier.matchParentSize(),
            )
        }
        // 这里的话短（哪一段、多少、百分之几），占一行就够。
        ChartReadout(
            reading = if (selected >= 0) describe(selected) else null,
            hint = stringResource(R.string.chart_hint_mini),
            lines = 1,
        )
        ChartLegend(series = series, hidden = hidden, onToggle = state::toggle)
    }
}

/**
 * 列表行里用的横条: 只有一条，没有图例，也不能点。
 *
 * 它旁边的文字已经写了是多少，所以读屏时不读它，也不只靠它表达。
 * 填的是"后台"在所有图里用的那个颜色。
 *
 * @param share 填多长，0 到 1。填的是什么比例由用它的地方定（总览页的流量排行里是"和第一名比"）。
 */
@Composable
fun MiniBarCompact(share: Float, modifier: Modifier = Modifier) {
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val fill = AppTheme.chart.background
    Canvas(modifier = modifier.fillMaxWidth().height(CompactBarHeight)) {
        val radius = CornerRadius(size.height / 2)
        drawRoundRect(color = track, size = size, cornerRadius = radius)
        // 再少也画出一个圆头: 有的不能画成空的。
        val width = (size.width * share).coerceIn(size.height, size.width)
        if (share > 0f) drawRoundRect(color = fill, size = Size(width, size.height), cornerRadius = radius)
    }
}

/**
 * 比例条里每一段从哪到哪（0 是最左，1 是最右）。
 *
 * 不是 0 的一段最少占 [LEAST]: 再少也看得见、点得到。多占的从最长的那一段里扣。
 *
 * 建好以后不再改（两个数组只在这里填一次），所以标成不可变的: 拿它当参数的界面函数才能跳过重组。
 */
@Immutable
private class ShareLayout(values: List<Long>) {
    val total: Long = values.fold(0L) { sum, value -> (sum + value.coerceAtLeast(0)).let { if (it < 0) Long.MAX_VALUE else it } }
    val start = FloatArray(values.size)
    val end = FloatArray(values.size)

    init {
        val widths = FloatArray(values.size) { index ->
            val value = values[index].coerceAtLeast(0)
            if (total <= 0 || value == 0L) 0f else (value.toDouble() / total).toFloat().coerceAtLeast(LEAST)
        }
        val over = widths.sum() - 1f
        if (over > 0f) {
            val largest = widths.indices.maxByOrNull { widths[it] } ?: 0
            widths[largest] = (widths[largest] - over).coerceAtLeast(LEAST)
        }
        var at = 0f
        for (index in widths.indices) {
            start[index] = at
            at = (at + widths[index]).coerceAtMost(1f)
            end[index] = at
        }
    }

    /** [x] 落在第几段。没有落在任何一段上时是 -1。 */
    fun segmentAt(x: Float): Int {
        for (index in start.indices) if (end[index] > start[index] && x >= start[index] && x <= end[index]) return index
        return -1
    }

    private companion object {
        const val LEAST = 0.03f
    }
}

/** 比例条上面盖着的一层看不见的节点，每一段一个: 读屏时可以一段一段地听，测试也靠它找到某一段。 */
@Composable
private fun SegmentNodes(layout: ShareLayout, hidden: Set<Int>, describe: (Int) -> String, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val shown = remember(layout, hidden) { layout.start.indices.filter { it !in hidden && layout.end[it] > layout.start[it] } }
    Layout(
        modifier = modifier,
        content = {
            for (index in shown) {
                key(index) {
                    Box(
                        Modifier
                            .semantics {
                                contentDescription = describe(index)
                                role = Role.Button
                                onClick {
                                    onSelect(index)
                                    true
                                }
                            }
                            .testTag(TestTags.CHART_SEGMENT),
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val lefts = shown.map { (width * layout.start[it]).roundToInt() }
        val rights = shown.map { (width * layout.end[it]).roundToInt() }
        val placeables = measurables.mapIndexed { index, measurable ->
            measurable.measure(Constraints.fixed((rights[index] - lefts[index]).coerceAtLeast(1), height))
        }
        layout(width, height) {
            placeables.forEachIndexed { index, placeable -> placeable.place(lefts[index], 0) }
        }
    }
}

private val MiniBarHeight = 12.dp
private val CompactBarHeight = 8.dp
private val MiniStroke = 1.5.dp
private val SelectedStroke = 2.dp
