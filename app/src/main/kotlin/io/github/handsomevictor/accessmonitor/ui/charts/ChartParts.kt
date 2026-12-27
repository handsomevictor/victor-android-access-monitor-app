package io.github.handsomevictor.accessmonitor.ui.charts

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.components.isLargeText
import io.github.handsomevictor.accessmonitor.ui.components.scaledIconSize
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons
import io.github.handsomevictor.accessmonitor.ui.theme.AppTheme
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import io.github.handsomevictor.accessmonitor.ui.theme.tabularNumbers
import kotlin.math.abs

/** 一个系列在图上画成什么形状。 */
enum class SeriesShape {
    /** 圆点（时间线上的前台访问）。 */
    DOT,

    /** 菱形（时间线上的后台访问）。 */
    DIAMOND,

    /** 方块（柱状图和比例条里的一段）。 */
    BLOCK,
}

/**
 * 一个系列长什么样: 名称、颜色、实心还是空心、什么形状。图和图例用同一个，所以两边一定对得上。
 *
 * 一对系列除了颜色不同，还一个实心一个空心: 分不清颜色、或者屏幕是黑白的时候也认得出。
 */
@Immutable
data class SeriesStyle(
    @param:StringRes val label: Int,
    val color: Color,
    val hollow: Boolean,
    val shape: SeriesShape,
) {
    /** 空心的里面填的淡色: 比底色深一点，看得出它占了多大一块。 */
    val soft: Color = color.copy(alpha = SOFT_ALPHA)

    private companion object {
        const val SOFT_ALPHA = 0.22f
    }
}

/**
 * 图表用到的系列，全在这里定义。
 *
 * 后台永远是紫色实心，前台永远是青绿空心；移动网络是洋红实心，Wi-Fi 是蓝色空心。
 * 列表的顺序就是系列的编号（和 `:core` 的 `chart` 包里说好的一样）。
 */
object ChartSeries {

    /** 时间线: 前台（0）是空心圆，后台（1）是实心菱形。 */
    @Composable
    fun timeline(): List<SeriesStyle> {
        val colors = AppTheme.chart
        return remember(colors) {
            listOf(
                SeriesStyle(R.string.chart_series_foreground, colors.foreground, hollow = true, shape = SeriesShape.DOT),
                SeriesStyle(R.string.chart_series_background, colors.background, hollow = false, shape = SeriesShape.DIAMOND),
            )
        }
    }

    /** 流量按前台和后台分: 后台（0）在下面，前台（1）叠在上面。 */
    @Composable
    fun ground(): List<SeriesStyle> {
        val colors = AppTheme.chart
        return remember(colors) {
            listOf(
                SeriesStyle(R.string.chart_series_background, colors.background, hollow = false, shape = SeriesShape.BLOCK),
                SeriesStyle(R.string.chart_series_foreground, colors.foreground, hollow = true, shape = SeriesShape.BLOCK),
            )
        }
    }

    /** 流量按网络分: 移动网络（0）在下面，Wi-Fi（1）叠在上面。 */
    @Composable
    fun network(): List<SeriesStyle> {
        val colors = AppTheme.chart
        return remember(colors) {
            listOf(
                SeriesStyle(R.string.chart_series_mobile, colors.mobile, hollow = false, shape = SeriesShape.BLOCK),
                SeriesStyle(R.string.chart_series_wifi, colors.wifi, hollow = true, shape = SeriesShape.BLOCK),
            )
        }
    }

    /** 使用时长: 只有一个系列。 */
    @Composable
    fun usage(): List<SeriesStyle> {
        val colors = AppTheme.chart
        return remember(colors) {
            listOf(SeriesStyle(R.string.chart_series_usage, colors.foreground, hollow = false, shape = SeriesShape.BLOCK))
        }
    }
}

/** 空心形状的线宽。 */
internal val MarkStroke = 2.dp

/**
 * 画一个系列的记号: 以 [centre] 为中心、半径 [radius]。图例里的小样和时间线上的标记都用它。
 *
 * @param path 画菱形用的路径，由调用的地方准备好一个反复用: 每一帧要画很多个，不能每个都新建。
 * @param backdrop 空心圆和空心菱形里面填的颜色（底色）: 盖住后面的线，看起来才是"空"的。
 */
internal fun DrawScope.drawMark(style: SeriesStyle, centre: Offset, radius: Float, stroke: Stroke, path: Path, backdrop: Color) {
    when (style.shape) {
        SeriesShape.DOT -> if (style.hollow) {
            drawCircle(backdrop, radius, centre)
            drawCircle(style.color, radius - stroke.width / 2, centre, style = stroke)
        } else {
            drawCircle(style.color, radius, centre)
        }
        SeriesShape.DIAMOND -> {
            // 菱形的尖角比同样半径的圆看起来小，画大一点，两种标记才一样显眼。
            val reach = radius * DIAMOND_REACH
            path.rewind()
            path.moveTo(centre.x, centre.y - reach)
            path.lineTo(centre.x + reach, centre.y)
            path.lineTo(centre.x, centre.y + reach)
            path.lineTo(centre.x - reach, centre.y)
            path.close()
            if (style.hollow) {
                drawPath(path, backdrop)
                drawPath(path, style.color, style = stroke)
            } else {
                drawPath(path, style.color)
            }
        }
        SeriesShape.BLOCK -> drawBlock(style, Offset(centre.x - radius, centre.y - radius), Size(radius * 2, radius * 2), stroke)
    }
}

/** 画一个方块: 实心的填满；空心的填淡色，再描一圈边。柱状图里的一段和比例条里的一段都用它。 */
internal fun DrawScope.drawBlock(style: SeriesStyle, topLeft: Offset, size: Size, stroke: Stroke) {
    if (!style.hollow) {
        drawRect(style.color, topLeft, size)
        return
    }
    drawRect(style.soft, topLeft, size)
    val line = stroke.width
    // 太小的一段描不出一圈边（边比它自己还粗）: 直接填实，至少看得见。
    if (size.width <= line * 2 || size.height <= line * 2) {
        drawRect(style.color, topLeft, size)
    } else {
        drawRect(style.color, Offset(topLeft.x + line / 2, topLeft.y + line / 2), Size(size.width - line, size.height - line), style = stroke)
    }
}

private const val DIAMOND_REACH = 1.25f

/**
 * 图例: 每个系列一项，带它在图上的样子和名称。点一下隐藏这个系列，再点一下显示。
 *
 * 隐藏的那一项名称上划一道线，读屏时念"已隐藏"。不只靠变灰表示。
 *
 * @param extra 排在后面的、不能点的说明（比如"没有记录"的那种底色是什么意思）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChartLegend(
    series: List<SeriesStyle>,
    hidden: Set<Int>,
    onToggle: (Int) -> Unit,
    modifier: Modifier = Modifier,
    extra: (@Composable () -> Unit)? = null,
) {
    val haptics = LocalHapticFeedback.current
    FlowRow(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        series.forEachIndexed { index, style ->
            val shown = index !in hidden
            val state = stringResource(if (shown) R.string.chart_legend_shown else R.string.chart_legend_hidden)
            Row(
                modifier = Modifier
                    .clip(MaterialTheme.shapes.small)
                    .toggleable(value = shown, role = Role.Checkbox) {
                        haptics.performHapticFeedback(if (it) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                        onToggle(index)
                    }
                    .semantics { stateDescription = state }
                    .testTag(TestTags.CHART_LEGEND_ITEM + index)
                    .heightIn(min = Spacing.touch)
                    .widthIn(min = Spacing.touch)
                    .padding(horizontal = Spacing.s),
                horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Swatch(style = style, shown = shown)
                Text(
                    text = stringResource(style.label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (shown) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    textDecoration = if (shown) null else TextDecoration.LineThrough,
                )
            }
        }
        extra?.invoke()
    }
}

/** 图例里的小样: 和图上画的是同一个形状、同一个颜色。隐藏的系列只留一个灰色的轮廓。 */
@Composable
private fun Swatch(style: SeriesStyle, shown: Boolean) {
    val backdrop = MaterialTheme.colorScheme.surfaceContainerLow
    val muted = MaterialTheme.colorScheme.outline
    val path = remember { Path() }
    Canvas(modifier = Modifier.size(scaledIconSize(SwatchSize))) {
        val stroke = Stroke(MarkStroke.toPx())
        val shownStyle = if (shown) style else style.copy(color = muted, hollow = true)
        // 留出菱形多伸出去的那一点，不被裁掉。
        drawMark(shownStyle, center, size.minDimension / 2 / DIAMOND_REACH, stroke, path, backdrop)
    }
}

/** 图例里不能点的一项: 一小块底色，和它是什么意思。 */
@Composable
internal fun LegendNote(color: Color, text: String) {
    Row(
        modifier = Modifier.heightIn(min = Spacing.touch).padding(horizontal = Spacing.s),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(modifier = Modifier.size(scaledIconSize(SwatchSize))) { drawRect(color) }
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private val SwatchSize = 16.dp

/**
 * 图上面的一行: 现在看的是哪一段时间，和缩小、放大、还原三个按钮。
 *
 * 缩放可以用双指，也可以用这几个按钮: 双指做不了、或者用读屏的时候，同样能缩放和还原。
 * 字体放得很大时按钮换到下一行，不和日期挤在一起。
 */
@Composable
internal fun ChartToolbar(
    caption: String,
    zoomed: Boolean,
    canZoomIn: Boolean,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onReset: () -> Unit,
) {
    val captionText: @Composable (Modifier) -> Unit = { modifier ->
        Text(
            text = caption,
            style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.testTag(TestTags.CHART_CAPTION),
        )
    }
    val buttons: @Composable () -> Unit = {
        IconButton(onClick = onZoomOut, enabled = zoomed, modifier = Modifier.testTag(TestTags.CHART_ZOOM_OUT)) {
            Icon(AppIcons.ZoomOut, contentDescription = stringResource(R.string.chart_zoom_out))
        }
        IconButton(onClick = onZoomIn, enabled = canZoomIn, modifier = Modifier.testTag(TestTags.CHART_ZOOM_IN)) {
            Icon(AppIcons.ZoomIn, contentDescription = stringResource(R.string.chart_zoom_in))
        }
        TextButton(onClick = onReset, enabled = zoomed, modifier = Modifier.testTag(TestTags.CHART_RESET)) {
            Text(stringResource(R.string.chart_reset))
        }
    }
    if (isLargeText()) {
        Column(modifier = Modifier.fillMaxWidth()) {
            captionText(Modifier)
            Row(verticalAlignment = Alignment.CenterVertically) { buttons() }
        }
    } else {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            captionText(Modifier.weight(1f))
            buttons()
        }
    }
}

/**
 * 图下面的一行字: 点了一个标记或者一根柱以后，它的数值和时间写在这里；没点的时候是一句怎么操作的提示。
 *
 * 写在图的外面，不是浮在图上的气泡: 不会挡住旁边的数据，字体放大以后也不会被裁掉。
 * 内容变了读屏会念出来。先占好 [lines] 行的高度，点一下的时候下面的内容不会跳。
 */
@Composable
internal fun ChartReadout(reading: String?, hint: String, modifier: Modifier = Modifier, lines: Int = 2) {
    Text(
        text = reading ?: hint,
        style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
        color = if (reading != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        minLines = lines,
        modifier = modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.testTag(TestTags.CHART_READOUT),
    )
}

/** 图上的手势要做的事。位置都是相对整张图的宽度的比例（0 是最左，1 是最右）。 */
@Stable
internal class ChartGestures(
    /** 现在是不是放大了。没放大时横着拖不归图管，留给页面滚动。 */
    val zoomed: () -> Boolean,
    /** 点了一下: 点在哪（像素），和整张图多大。 */
    val onTap: (position: Offset, size: IntSize) -> Unit,
    val onDoubleTap: () -> Unit = {},

    /** 双指缩放: 放大几倍，以哪里为中心。 */
    val onZoom: (factor: Float, focus: Float) -> Unit = { _, _ -> },

    /** 拖动: 手指往右挪了整张图宽度的多少（往左是负数）。 */
    val onPan: (fraction: Float) -> Unit = {},
)

/**
 * 图上的手势: 点一下、双击、双指缩放、放大以后横着拖。
 *
 * 没有用现成的"缩放手势": 它一按下就把竖着的滑动也拿走，图所在的页面就滚不动了。这里只在确实是双指、
 * 或者已经放大并且手指是横着走的时候才把手势拿过来，别的情况留给页面去滚动。
 * 点一下马上就算，不等"是不是双击": 双击是第二下落下时才认出来的。
 */
@Composable
internal fun Modifier.chartGestures(gestures: ChartGestures): Modifier {
    val current by rememberUpdatedState(gestures)
    return pointerInput(Unit) {
        val slop = viewConfiguration.touchSlop
        var lastTapTime = Long.MIN_VALUE
        var lastTap = Offset.Unspecified
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var moved = false
            var pinched = false
            var dragging = false
            var totalX = 0f
            var totalY = 0f
            var upTime = down.uptimeMillis
            do {
                val event = awaitPointerEvent()
                val pressed = event.changes.count { it.pressed }
                if (pressed >= 2) {
                    pinched = true
                    val zoom = event.calculateZoom()
                    val centroid = event.calculateCentroid(useCurrent = false)
                    val pan = event.calculatePan()
                    if (size.width > 0 && centroid != Offset.Unspecified) {
                        if (zoom != 1f) current.onZoom(zoom, centroid.x / size.width)
                        if (pan.x != 0f) current.onPan(pan.x / size.width)
                    }
                    for (change in event.changes) change.consume()
                } else if (pressed == 1 && !pinched) {
                    val change = event.changes.first { it.pressed }
                    val delta = change.positionChange()
                    totalX += delta.x
                    totalY += delta.y
                    if (abs(totalX) > slop || abs(totalY) > slop) moved = true
                    if (!dragging && current.zoomed() && abs(totalX) > slop && abs(totalX) > abs(totalY) && !change.isConsumed) dragging = true
                    if (dragging && size.width > 0) {
                        current.onPan(delta.x / size.width)
                        change.consume()
                    }
                }
                for (change in event.changes) upTime = maxOf(upTime, change.uptimeMillis)
            } while (event.changes.any { it.pressed })
            if (moved || pinched) return@awaitEachGesture
            val near = lastTap != Offset.Unspecified && (down.position - lastTap).getDistance() <= viewConfiguration.touchSlop * DOUBLE_TAP_SLOPS
            if (near && down.uptimeMillis - lastTapTime <= viewConfiguration.doubleTapTimeoutMillis) {
                lastTapTime = Long.MIN_VALUE
                lastTap = Offset.Unspecified
                current.onDoubleTap()
            } else {
                lastTapTime = upTime
                lastTap = down.position
                current.onTap(down.position, size)
            }
        }
    }
}

/** 双击的两下最多隔多远（触摸移动容差的几倍）: 手指抬起再落下不会正好在同一个点。 */
private const val DOUBLE_TAP_SLOPS = 4f
