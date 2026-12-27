package io.github.handsomevictor.accessmonitor.core.chart

import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import kotlin.math.roundToLong

/**
 * 图上的一段时间 [[start], [end])，毫秒时间戳。[end] 一定比 [start] 大，长度不超出 Long 的范围。
 */
data class TimeWindow(val start: Long, val end: Long) {
    init {
        // 两头差得太远时相减会绕回成负数，一并拒绝。
        require(end > start && end - start > 0) { "时间段是空的或者太长: $start 到 $end" }
    }

    val span: Long get() = end - start

    operator fun contains(time: Long): Boolean = time in start until end

    /** [[from], [to]] 和这段时间有没有重叠。一个时间点（[from] 等于 [to]）落在里面也算。 */
    fun overlaps(from: Long, to: Long): Boolean = from < end && to >= start

    /** [time] 在这段时间里的位置: 开头是 0，结尾是 1。在这段时间之外时小于 0 或大于 1。 */
    fun fraction(time: Long): Float = ((time - start).toDouble() / span).toFloat()

    /** [fraction] 这个位置（0 是开头，1 是结尾）对应的时间。不会超出这段时间。 */
    fun timeAt(fraction: Float): Long {
        val at = if (fraction.isNaN()) 0.0 else fraction.toDouble().coerceIn(0.0, 1.0)
        return (start + (span * at).roundToLong()).coerceIn(start, end - 1)
    }
}

/** 图表能选的时间范围。 */
enum class ChartRange(val days: Int) {
    DAY(1),
    WEEK(7),
    MONTH(30),
    ;

    /** 这个范围有多长。 */
    val span: Long get() = days * TimeBuckets.DAY
}

/**
 * 缩放和拖动: 在整段时间 `full` 里换一段来看。纯计算。
 *
 * 结果永远在 `full` 之内，长度不短于最短长度、不长于 `full`。
 */
object ChartZoom {

    /**
     * 把 [window] 收进 [full]: 太长就缩到 [full] 那么长，太短就放到 [minSpan]，超出去的部分挪回来。
     */
    fun fit(full: TimeWindow, window: TimeWindow, minSpan: Long): TimeWindow =
        place(full, window.start, window.span.coerceIn(least(full, minSpan), full.span))

    /**
     * 缩放。
     *
     * @param factor 放大几倍。大于 1 是放大（看到的时间变短），小于 1 是缩小。不是正数时不变。
     * @param focus 以哪里为中心，0 是 [visible] 的开头，1 是结尾。这个位置上的时间缩放前后不变（碰到边界时除外）。
     */
    fun zoom(full: TimeWindow, visible: TimeWindow, factor: Double, focus: Double, minSpan: Long): TimeWindow {
        val current = fit(full, visible, minSpan)
        if (factor.isNaN() || factor <= 0.0) return current
        val at = if (focus.isNaN()) HALF else focus.coerceIn(0.0, 1.0)
        val span = (current.span / factor).coerceIn(least(full, minSpan).toDouble(), full.span.toDouble()).roundToLong()
        val anchor = current.start + current.span * at
        return place(full, (anchor - span * at).roundToLong(), span)
    }

    /** 拖动: 往后挪 [delta] 毫秒（负数是往前）。到头了就停在边上。 */
    fun pan(full: TimeWindow, visible: TimeWindow, delta: Long): TimeWindow {
        val current = fit(full, visible, minSpan = 1)
        // 挪动的距离不会超过整段的长度，先收一下，加起来才不会超出 Long 的范围。
        val shift = delta.coerceIn(-full.span, full.span)
        val start = if (shift >= 0) {
            if (current.start > Long.MAX_VALUE - shift) Long.MAX_VALUE else current.start + shift
        } else {
            if (current.start < Long.MIN_VALUE - shift) Long.MIN_VALUE else current.start + shift
        }
        return place(full, start, current.span)
    }

    /** 现在看的是不是比整段短（放大了）。 */
    fun isZoomed(full: TimeWindow, visible: TimeWindow): Boolean = visible.span < full.span

    private const val HALF = 0.5

    private fun least(full: TimeWindow, minSpan: Long): Long = minSpan.coerceIn(1, full.span)

    private fun place(full: TimeWindow, start: Long, span: Long): TimeWindow {
        val from = start.coerceIn(full.start, full.end - span)
        return TimeWindow(from, from + span)
    }
}
