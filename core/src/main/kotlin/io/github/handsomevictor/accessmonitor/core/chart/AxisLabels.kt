package io.github.handsomevictor.accessmonitor.core.chart

import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.ceil

/** 一个要画出来的坐标轴标签: 第几个候选，以及它的左边画在哪。 */
data class PlacedLabel(val index: Int, val left: Float)

/**
 * 横轴上的字怎么放才不重叠。纯计算，长度的单位由调用方定（像素）。
 *
 * 字体放大以后一个标签可能比几根柱还宽: 放不下就少画几个，不缩小字，不截断。
 */
object AxisLabels {

    /**
     * 一个标签要占 [label] 宽、两个标签之间至少隔 [gap]，而相邻两个候选位置只隔 [slot] 时，每隔几个画一个。至少是 1。
     */
    fun step(slot: Float, label: Float, gap: Float): Int {
        if (!(slot > 0f) || label.isNaN() || gap.isNaN()) return 1
        val every = ceil(((label + gap).coerceAtLeast(0f) / slot).toDouble())
        return if (every >= Int.MAX_VALUE) Int.MAX_VALUE else every.toInt().coerceAtLeast(1)
    }

    /**
     * 从候选标签里挑出互不重叠的。
     *
     * - 每个标签以它的位置为中心；靠边的往里挪，不画到 [[min], [max]] 外面。
     * - 从右往左挑: 最右边的（最近的时间）优先，和已经放下的挨得太近（不到 [gap]）的不画。
     * - 位置在 [[min], [max]] 之外的、比整条轴还宽的不画。
     *
     * @param centres 每个候选标签的中心位置，从小到大。
     * @param widths 每个候选标签的宽度，和 [centres] 一一对应。
     * @return 要画的标签，从左到右。
     */
    fun place(centres: List<Float>, widths: List<Float>, min: Float, max: Float, gap: Float): List<PlacedLabel> {
        require(centres.size == widths.size) { "位置和宽度的个数不一样" }
        val placed = ArrayList<PlacedLabel>()
        var limit = Float.POSITIVE_INFINITY
        for (index in centres.indices.reversed()) {
            val centre = centres[index]
            val width = widths[index]
            if (!fits(centre, width, min, max)) continue
            val left = (centre - width / 2).coerceIn(min, max - width)
            if (left + width + gap > limit) continue
            placed += PlacedLabel(index, left)
            limit = left
        }
        placed.reverse()
        return placed
    }

    /** 这个候选的位置在轴的范围里，它的字也不比整条轴宽。 */
    private fun fits(centre: Float, width: Float, min: Float, max: Float): Boolean =
        !centre.isNaN() && !width.isNaN() && centre >= min && centre <= max && width <= max - min

    /**
     * 每隔几个画一个，画出来的间隔都一样、互不重叠。候选是等距的（比如一天一根柱）。
     *
     * 从 [anchor] 那个候选往两边每隔 n 个取一个。n 从算出来刚好放得下的最小值开始；
     * 取到的只要有一个放不下（标签有宽有窄，靠边的还要往里挪），就把 n 加大再试，直到取到的都放得下。
     * 不这样做的话会画出"隔 5 天、隔 10 天、又隔 5 天"的轴。
     *
     * @param centres 每个候选的中心位置，从小到大。
     * @param widths 每个候选的字有多宽，和 [centres] 一一对应。
     * @param anchor 一定从它数起的那个候选是第几个。可以在 [centres] 的范围之外:
     *   它自己滚到看不见的地方了，间隔还是从它数起，拖动的时候标签才不会换来换去。
     * @return 要画的标签，从左到右。
     */
    fun even(centres: List<Float>, widths: List<Float>, min: Float, max: Float, gap: Float, anchor: Int = centres.lastIndex): List<PlacedLabel> {
        require(centres.size == widths.size) { "位置和宽度的个数不一样" }
        val count = centres.size
        if (count == 0) return emptyList()
        val slot = if (count > 1) (centres[count - 1] - centres[0]) / (count - 1) else 0f
        var widest = 0f
        for (width in widths) if (width > widest) widest = width
        var result = emptyList<PlacedLabel>()
        // 最多隔到"整条轴上只取一个"为止。
        for (every in step(slot, widest, gap).coerceAtMost(count)..count) {
            val chosen = centres.indices.filter { Math.floorMod(anchor - it, every) == 0 }
            val placed = place(chosen.map { centres[it] }, chosen.map { widths[it] }, min, max, gap)
            result = placed.map { PlacedLabel(chosen[it.index], it.left) }
            if (placed.size == chosen.count { fits(centres[it], widths[it], min, max) }) break
        }
        return result
    }
}

/** 时间轴上的一个刻度。[dayStart]: 它正好是一天的开头（这时标签写日期，不写几点）。 */
data class TimeTick(val time: Long, val dayStart: Boolean)

/** 给时间轴挑刻度: 落在整点或者一天的开头上，间隔是 1、2、3、6、12 小时或者 1、2、7、14 天这样的数。 */
object TimeTicks {

    private val HOUR_STEPS = listOf(1, 2, 3, 6, 12)
    private val DAY_STEPS = listOf(1, 2, 7, 14, 28, 56, 112, 224, 448)
    private const val HOURS_PER_DAY = 24

    /**
     * [window] 里的刻度，从早到晚。
     *
     * 按 [zone] 时区取整点和一天的开头。按天取的时候从 [window] 的最后一天往前数，所以最近的那一天总有刻度。
     * 范围太长、最大的间隔也放不下时，只留最后的几个。
     *
     * @param maxCount 按小时取时最多几个（至少按 1 个算）。
     * @param maxDays 按天取时最多几个。两个分开给，是因为两种标签不一样宽:
     *   "几点几分"可能比日期宽得多，都按宽的算的话，本来放得下的日期也会被隔掉。
     */
    fun pick(window: TimeWindow, zone: ZoneId, maxCount: Int, maxDays: Int = maxCount): List<TimeTick> {
        val most = maxCount.coerceAtLeast(1)
        val hours = HOUR_STEPS.firstOrNull { window.span / (it * TimeBuckets.HOUR) <= most }
        if (hours != null) return latest(hourly(window, zone, hours), most)
        val mostDays = maxDays.coerceAtLeast(1)
        val days = DAY_STEPS.firstOrNull { window.span / (it * TimeBuckets.DAY) <= mostDays } ?: DAY_STEPS.last()
        return latest(daily(window, zone, days), mostDays)
    }

    /** 范围的两头各带上一个整点时会多出一个；间隔表用完了也可能还是太多。多出来的从最早的开始去掉。 */
    private fun latest(ticks: List<TimeTick>, most: Int): List<TimeTick> = if (ticks.size > most) ticks.takeLast(most) else ticks

    private fun hourly(window: TimeWindow, zone: ZoneId, every: Int): List<TimeTick> {
        val ticks = ArrayList<TimeTick>()
        var date = at(window.start, zone).toLocalDate()
        val last = at(window.end - 1, zone).toLocalDate()
        while (!date.isAfter(last)) {
            val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
            for (hour in 0 until HOURS_PER_DAY step every) {
                val local = date.atTime(hour, 0).atZone(zone)
                // 换夏令时那天被跳过去的整点不存在（系统会把它换成后面的一个时刻），不画。
                if (local.hour != hour || local.minute != 0) continue
                val millis = local.toInstant().toEpochMilli()
                if (millis in window) ticks += TimeTick(millis, dayStart = millis == dayStart)
            }
            date = date.plusDays(1)
        }
        return ticks
    }

    private fun daily(window: TimeWindow, zone: ZoneId, every: Int): List<TimeTick> {
        val ticks = ArrayList<TimeTick>()
        var day = at(window.end - 1, zone).toLocalDate()
        var millis = day.atStartOfDay(zone).toInstant().toEpochMilli()
        while (millis >= window.start && ticks.size < TimeBuckets.MAX_BUCKETS) {
            ticks += TimeTick(millis, dayStart = true)
            day = day.minusDays(every.toLong())
            millis = day.atStartOfDay(zone).toInstant().toEpochMilli()
        }
        ticks.reverse()
        return ticks
    }

    private fun at(time: Long, zone: ZoneId): ZonedDateTime = Instant.ofEpochMilli(time).atZone(zone)
}
