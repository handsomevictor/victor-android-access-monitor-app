package io.github.handsomevictor.accessmonitor.ui.charts

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import io.github.handsomevictor.accessmonitor.core.chart.ChartZoom
import io.github.handsomevictor.accessmonitor.core.chart.TimeWindow

/**
 * 图上选中的那一个: 时间线上的一个标记，或者柱状图里的一天。
 *
 * 记的是"它是谁"（哪一行、什么时间、哪个系列），不是它在列表里排第几: 数据刷新以后顺序可能变，还能找回同一个。
 *
 * @param row 时间线上是数据类别的序号；柱状图只有一行，是 0。
 * @param time 标记的时间，或者那一天从什么时候开始。
 * @param series 时间线上是前台还是后台；柱状图选的是一整天，是 -1。
 */
@Immutable
data class ChartSelection(val row: Int, val time: Long, val series: Int = -1)

/**
 * 一张图上用户动过的地方: 隐藏了哪些系列、放大到了哪一段时间、选中了哪一个。
 *
 * 数据（图上有什么）不在这里: 它由页面的状态给。这里只有"怎么看"，转屏和进程被回收以后都能恢复。
 */
@Stable
class ChartState internal constructor(hidden: Set<Int>, window: TimeWindow?, selection: ChartSelection?) {

    /** 隐藏了的系列。 */
    var hidden: Set<Int> by mutableStateOf(hidden)
        private set

    /** 放大以后看的那一段时间。没放大时是 null: 看整段，整段变了也跟着变。 */
    var window: TimeWindow? by mutableStateOf(window)
        private set

    var selection: ChartSelection? by mutableStateOf(selection)
        private set

    /** 现在看的是哪一段。放大过的那一段会收进 [full] 里（数据的范围变了以后它可能超出去）。 */
    fun visible(full: TimeWindow, minSpan: Long): TimeWindow {
        val custom = window ?: return full
        val fitted = ChartZoom.fit(full, custom, minSpan)
        return if (ChartZoom.isZoomed(full, fitted)) fitted else full
    }

    fun isZoomed(full: TimeWindow, minSpan: Long): Boolean = visible(full, minSpan) != full

    /** 还能不能再放大。 */
    fun canZoomIn(full: TimeWindow, minSpan: Long): Boolean = visible(full, minSpan).span > minSpan.coerceIn(1, full.span)

    fun toggle(series: Int) {
        hidden = if (series in hidden) hidden - series else hidden + series
        // 选中的那个被隐藏了，就不再选中: 不能显示一个图上看不见的东西的数值。
        if (selection?.series == series && series in hidden) selection = null
    }

    fun select(selection: ChartSelection?) {
        this.selection = selection
    }

    /**
     * 缩放。
     *
     * @param factor 放大几倍，小于 1 是缩小。
     * @param focus 以哪里为中心（0 是现在看的这一段的开头，1 是结尾）。
     */
    fun zoom(full: TimeWindow, minSpan: Long, factor: Double, focus: Double) {
        val next = ChartZoom.zoom(full, visible(full, minSpan), factor, focus, minSpan)
        window = next.takeIf { ChartZoom.isZoomed(full, it) }
    }

    /** 拖动: 往后挪 [delta] 毫秒。没放大时拖不动。 */
    fun pan(full: TimeWindow, minSpan: Long, delta: Long) {
        if (window == null) return
        window = ChartZoom.pan(full, visible(full, minSpan), delta)
    }

    /** 还原: 回到整段。隐藏的系列不动（那是另一件事，图例上点一下就回来）。 */
    fun reset() {
        window = null
    }

    internal companion object {
        private const val NONE = Long.MIN_VALUE

        /** 存成一串数: 隐藏的系列个数和它们、放大的起止（没有时是两个占位）、选中的那个（没有时是三个占位）。 */
        val Saver: Saver<ChartState, Any> = listSaver(
            save = { state ->
                buildList {
                    add(state.hidden.size.toLong())
                    for (series in state.hidden) add(series.toLong())
                    add(state.window?.start ?: NONE)
                    add(state.window?.end ?: NONE)
                    val selection = state.selection
                    add(selection?.row?.toLong() ?: NONE)
                    add(selection?.time ?: NONE)
                    add(selection?.series?.toLong() ?: NONE)
                }
            },
            restore = { saved ->
                val count = saved[0].toInt()
                val rest = saved.drop(1 + count)
                ChartState(
                    hidden = saved.subList(1, 1 + count).mapTo(LinkedHashSet()) { it.toInt() },
                    window = if (rest[0] == NONE || rest[1] <= rest[0]) null else TimeWindow(rest[0], rest[1]),
                    selection = if (rest[2] == NONE) null else ChartSelection(rest[2].toInt(), rest[3], rest[4].toInt()),
                )
            },
        )
    }
}

/**
 * 记住一张图的 [ChartState]。
 *
 * @param initial 一开始是什么样。平时用默认的；截图测试用它直接拍"选中了一个""隐藏了一个系列"的样子。
 */
@Composable
fun rememberChartState(initial: ChartInitial = ChartInitial.Default): ChartState =
    rememberSaveable(saver = ChartState.Saver) { ChartState(initial.hidden, initial.window, initial.selection) }

/** 一张图刚出现时的样子。 */
@Immutable
data class ChartInitial(
    val hidden: Set<Int> = emptySet(),
    val window: TimeWindow? = null,
    val selection: ChartSelection? = null,
) {
    companion object {
        val Default = ChartInitial()
    }
}
