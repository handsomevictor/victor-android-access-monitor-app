package io.github.handsomevictor.accessmonitor.core.chart

import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.UsageDay
import io.github.handsomevictor.accessmonitor.core.time.TimeBucket
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import java.time.Instant
import java.time.ZoneId

/**
 * 柱状图里的一根柱: 一天。
 *
 * @param day 这是哪一天（从 1970-01-01 起的第几天，按划分这一天时用的时区）。写日期用它，不用再管时区。
 * @param values 每个系列在这一天的数值，和 [BarChartData.seriesCount] 一一对应，都不是负数。
 * @param known 这一天有没有记录。没有记录的那几天数值是 0，但那是"不知道"，不是"没有": 界面要另外标出来。
 */
data class Bar(val day: Long, val start: Long, val end: Long, val values: List<Long>, val known: Boolean = true) {
    /** 各个系列加起来。超出范围时取最大值，不会绕回成负数。 */
    val total: Long = values.fold(0L, ::saturatingPlus)
}

/** 按天的柱状图: 一段时间，一天一根柱，每根柱里几个系列叠在一起。 */
data class BarChartData(val window: TimeWindow, val seriesCount: Int, val bars: List<Bar>) {
    /** 每个系列在整段时间里的合计。 */
    val totals: List<Long> = (0 until seriesCount).map { series -> bars.fold(0L) { sum, bar -> saturatingPlus(sum, bar.values[series]) } }

    /** 全部加起来。 */
    val total: Long = totals.fold(0L, ::saturatingPlus)

    /** 有记录的那些天里一点数都没有。 */
    val isEmpty: Boolean get() = total == 0L
}

/** 一根柱里的一段: 哪个系列，从多少叠到多少。 */
data class BarSegment(val series: Int, val from: Long, val to: Long)

/**
 * 摆好位置的一根柱。
 *
 * @param index 它是 [BarChartData.bars] 里的第几根。
 * @param from 左边在哪（0 是看得见的这段时间的开头，1 是结尾）。只露出一半的柱会小于 0 或大于 1。
 * @param segments 没有隐藏的系列从下往上叠。数值是 0 的系列不占一段。
 */
data class PlacedBar(val index: Int, val from: Float, val to: Float, val segments: List<BarSegment>, val known: Boolean) {
    /** 这根柱叠起来有多高。 */
    val top: Long get() = segments.lastOrNull()?.to ?: 0L
}

/** 一张柱状图现在该怎么画: 竖轴，和看得见的每根柱。 */
data class BarPlot(val axis: ValueAxis, val bars: List<PlacedBar>)

/** 流量的柱状图按什么分系列。 */
enum class TrafficSplit {
    /** 后台（系列 0）和前台（系列 1）。 */
    GROUND,

    /** 移动网络（系列 0）和 Wi-Fi（系列 1）。 */
    NETWORK,
}

/** 一段时间里的使用情况合计。 */
data class UsageTotals(
    /** 有几天打开过。 */
    val daysUsed: Int,

    /** 在前台（用户看得见）一共多久。 */
    val foregroundMs: Long,

    /** 前台服务一共运行了多久。 */
    val serviceMs: Long,

    /** 最近一次打开的时间。这段时间里没打开过时是 null。 */
    val lastUsed: Long?,
)

/** 把按天的记录整理成柱状图，以及缩放、隐藏系列以后每根柱画在哪。纯计算。 */
object BarCharts {

    /** 流量的系列个数: 后台和前台，或者移动网络和 Wi-Fi。 */
    const val TRAFFIC_SERIES: Int = 2

    /** 流量的图从哪一天（UTC 零点）开始: 含 [now] 那一天在内的 [days] 天。 */
    fun trafficSince(now: Long, days: Int): Long =
        (Math.floorDiv(now, TimeBuckets.DAY) - (days - 1)) * TimeBuckets.DAY

    /**
     * 一个 UID 的流量，按天一根柱。流量是按 UTC 的天存的，所以这里的一天也是 UTC 的一天。
     *
     * @param since 从哪一天（UTC 零点）开始。
     * @param until 到什么时候为止（通常是现在）。它所在的那一天也有一根柱。不比 [since] 早。
     * @param recordedSince 流量的存档从哪一天（UTC 零点）开始有。比它早的那几天标成没有记录。
     *   null 表示一点存档都没有，每一天都是没有记录。
     */
    fun traffic(usage: List<NetUsage>, since: Long, until: Long, split: TrafficSplit, recordedSince: Long?): BarChartData {
        val days = TimeBuckets.fixed(since, after(until), TimeBuckets.DAY)
        val sums = Array(days.size) { LongArray(TRAFFIC_SERIES) }
        for (item in usage) {
            val index = TimeBuckets.indexOf(days, item.startTime)
            if (index < 0) continue
            val background = saturatingPlus(item.rxBackground, item.txBackground)
            val foreground = saturatingPlus(item.rxForeground, item.txForeground)
            val (first, second) = when (split) {
                TrafficSplit.GROUND -> background to foreground
                TrafficSplit.NETWORK -> {
                    val all = saturatingPlus(background, foreground)
                    if (item.network == NetworkType.MOBILE) all to 0L else 0L to all
                }
            }
            sums[index][0] = saturatingPlus(sums[index][0], first)
            sums[index][1] = saturatingPlus(sums[index][1], second)
        }
        return chart(days, TRAFFIC_SERIES) { index, day ->
            Bar(
                day = Math.floorDiv(day.start, TimeBuckets.DAY),
                start = day.start,
                end = day.end,
                values = sums[index].toList(),
                known = recordedSince != null && day.start >= recordedSince,
            )
        }
    }

    /**
     * 一个应用每天在前台的时长，按 [zone] 时区的天一根柱（只有一个系列）。
     *
     * 系统给的每一段记录算在它开始的那一天。
     *
     * @param recordedSince 使用情况的存档最早的一段从什么时候开始。那一天之前的标成没有记录。null 表示一点存档都没有。
     */
    fun usage(days: List<UsageDay>, since: Long, until: Long, zone: ZoneId, recordedSince: Long?): BarChartData {
        val buckets = TimeBuckets.days(since, after(until), zone)
        val sums = LongArray(buckets.size)
        for (item in days) {
            val index = TimeBuckets.indexOf(buckets, item.startTime)
            if (index >= 0) sums[index] = saturatingPlus(sums[index], item.foregroundMs)
        }
        return chart(buckets, seriesCount = 1) { index, day ->
            Bar(
                day = Instant.ofEpochMilli(day.start).atZone(zone).toLocalDate().toEpochDay(),
                start = day.start,
                end = day.end,
                values = listOf(sums[index]),
                known = recordedSince != null && day.end > recordedSince,
            )
        }
    }

    /** 使用时长的图从什么时候开始: 含 [now] 那一天在内的 [days] 天，按 [zone] 时区从那一天的零点算起。 */
    fun usageSince(now: Long, days: Int, zone: ZoneId): Long =
        Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusDays((days - 1).toLong()).atStartOfDay(zone).toInstant().toEpochMilli()

    /**
     * [days] 里从 [since] 起（按每一段的开始时间）到 [now] 为止的合计。时间在 [now] 之后的"最近打开"不算。
     * "有几天打开过"按 [zone] 时区的天数，和 [usage] 画出来的柱对得上。
     */
    fun usageTotals(days: List<UsageDay>, since: Long, now: Long, zone: ZoneId): UsageTotals {
        val within = days.filter { it.startTime in since..now }
        return UsageTotals(
            daysUsed = within.filter { it.foregroundMs > 0 }
                .map { Instant.ofEpochMilli(it.startTime).atZone(zone).toLocalDate() }
                .distinct().size,
            foregroundMs = within.fold(0L) { sum, day -> saturatingPlus(sum, day.foregroundMs) },
            serviceMs = within.fold(0L) { sum, day -> saturatingPlus(sum, day.foregroundServiceMs) },
            lastUsed = within.mapNotNull { it.lastUsed }.filter { it <= now }.maxOrNull(),
        )
    }

    /**
     * 现在该怎么画: 只看 [visible] 这段时间，[hidden] 里的系列不画。
     *
     * - 只有和 [visible] 有重叠的柱。
     * - 竖轴按看得见的柱里最高的那根来定，所以放大到几天流量很少的日子时，它们不会矮得看不见。
     * - 每根柱里各段的高度加起来，等于它没有隐藏的那些系列的数值之和。
     */
    fun plot(data: BarChartData, visible: TimeWindow, hidden: Set<Int>, unit: ValueUnit): BarPlot {
        val placed = ArrayList<PlacedBar>()
        var highest = 0L
        for (index in data.bars.indices) {
            val bar = data.bars[index]
            // 柱是 [start, end)，正好从这段时间的结尾开始的那一根不算。
            if (bar.start >= visible.end || bar.end <= visible.start) continue
            val segments = ArrayList<BarSegment>(data.seriesCount)
            var base = 0L
            for (series in 0 until data.seriesCount) {
                val value = bar.values[series]
                if (series in hidden || value <= 0) continue
                val top = saturatingPlus(base, value)
                segments += BarSegment(series, base, top)
                base = top
            }
            highest = maxOf(highest, base)
            placed += PlacedBar(index, visible.fraction(bar.start), visible.fraction(bar.end), segments, bar.known)
        }
        return BarPlot(ValueAxes.of(unit, highest), placed)
    }

    /**
     * 点在 [x] 这个位置（0 是 [visible] 的开头，1 是结尾）时点中了第几根柱。点在图外面、或者那里没有柱时返回 -1。
     * 点一根柱的上面、下面都算点中它: 柱很矮时也点得到。
     */
    fun hit(data: BarChartData, visible: TimeWindow, x: Float): Int {
        if (x.isNaN() || x < 0f || x > 1f) return -1
        val time = visible.timeAt(x)
        return data.bars.indexOfFirst { time >= it.start && time < it.end }
    }

    /** [until] 这一毫秒也要算在里面，所以结尾（不含）是它的后一毫秒。 */
    private fun after(until: Long): Long = if (until == Long.MAX_VALUE) until else until + 1

    private inline fun chart(days: List<TimeBucket>, seriesCount: Int, bar: (Int, TimeBucket) -> Bar): BarChartData {
        require(days.isNotEmpty()) { "时间段是空的" }
        return BarChartData(TimeWindow(days.first().start, days.last().end), seriesCount, days.mapIndexed(bar))
    }
}

/** 两个不是负数的数相加。负数当成 0；超出范围时取最大值，不会绕回成负数。 */
internal fun saturatingPlus(a: Long, b: Long): Long {
    val sum = a.coerceAtLeast(0) + b.coerceAtLeast(0)
    return if (sum < 0) Long.MAX_VALUE else sum
}
