package io.github.handsomevictor.accessmonitor.ui.charts

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.chart.Bar
import io.github.handsomevictor.accessmonitor.core.chart.Share
import io.github.handsomevictor.accessmonitor.core.chart.TimeTick
import io.github.handsomevictor.accessmonitor.core.chart.TimeWindow
import io.github.handsomevictor.accessmonitor.core.chart.TimelineMark
import io.github.handsomevictor.accessmonitor.core.chart.TimelineRow
import io.github.handsomevictor.accessmonitor.core.chart.ValueUnit
import io.github.handsomevictor.accessmonitor.core.format.ByteFormat
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import io.github.handsomevictor.accessmonitor.ui.components.WhenText
import java.time.ZoneId
import java.util.Locale

/**
 * 把图表里的数写成文字: 坐标轴上的字、点一下以后显示的那句话、读屏时念的摘要。
 *
 * 不是 Composable，所以可以直接在测试里用，也可以在 `remember` 里用。
 *
 * @param resources 当前语言的资源。
 * @param zone 时间按哪个时区写。
 */
// 同一种语言、同一个时区下，同样的输入永远给出同样的文字；里面没有会变的状态。
@Stable
class ChartText(private val resources: Resources, private val zone: ZoneId = ZoneId.systemDefault()) {

    /** 日期和时间的写法和页面上别的地方用同一套。 */
    private val whenText = WhenText(resources, zone)

    private fun text(@StringRes id: Int, vararg args: Any): String = resources.getString(id, *args)

    // ---------------------------------------------------------------- 时间

    /** 几月几日，不带年份: 图表最长只看 30 天，年份只占地方。[epochDay] 是从 1970-01-01 起的第几天。 */
    fun date(epochDay: Long): String = whenText.monthDay(epochDay)

    /** 几点几分。 */
    fun clock(time: Long): String = whenText.clock(time)

    /** 几月几日几点几分。 */
    fun moment(time: Long): String = "${date(dayOf(time))} ${clock(time)}"

    /** 时间轴上一个刻度的字: 一天的开头写日期，别的写几点。 */
    fun tick(tick: TimeTick): String = if (tick.dayStart) date(dayOf(tick.time)) else clock(tick.time)

    /** 现在看的是哪一段时间。不到两天的写到几点几分，再长的只写日期。 */
    fun caption(window: TimeWindow): String {
        val last = window.end - 1
        return if (window.span < 2 * TimeBuckets.DAY) {
            text(R.string.chart_range_caption, moment(window.start), moment(last))
        } else {
            text(R.string.chart_range_caption, date(dayOf(window.start)), date(dayOf(last)))
        }
    }

    /** 现在看的是哪几天（柱状图用: 每根柱已经算好了自己是哪一天）。 */
    fun caption(firstDay: Long, lastDay: Long): String = text(R.string.chart_range_caption, date(firstDay), date(lastDay))

    private fun dayOf(time: Long): Long = whenText.dayOf(time)

    // ---------------------------------------------------------------- 数值

    fun bytes(value: Long): String = ByteFormat.format(value).display()

    /**
     * 时长: "2 小时 5 分钟""45 分钟"。按分钟四舍五入；不到一分钟但不是 0 的写"不到 1 分钟"，不写成 0。
     */
    fun duration(ms: Long): String {
        val value = ms.coerceAtLeast(0)
        if (value in 1 until TimeBuckets.MINUTE) return text(R.string.chart_duration_under_minute)
        val minutes = rounded(value, TimeBuckets.MINUTE)
        val hours = minutes / MINUTES_PER_HOUR
        val rest = (minutes % MINUTES_PER_HOUR).toInt()
        return when {
            hours == 0L -> text(R.string.chart_duration_m, rest)
            rest == 0 -> text(R.string.chart_duration_h, hours)
            else -> text(R.string.chart_duration_hm, hours, rest)
        }
    }

    /**
     * 可能有好几天的时长（不限时的抓包可以开几十天）: 超过 48 小时的写成"40 天 2 小时"，按小时四舍五入，
     * 整天的不写"0 小时"。48 小时以内的和 [duration] 一样: 这么短的写成小时更好读，也不丢分钟。
     */
    fun longDuration(ms: Long): String {
        val value = ms.coerceAtLeast(0)
        // 按分钟四舍五入以后不超过 48 小时的，[duration] 会写成"48 小时"或者更短: 照它写。
        if (rounded(value, TimeBuckets.MINUTE) <= DAYS_ABOVE_HOURS * MINUTES_PER_HOUR) return duration(value)
        val hours = rounded(value, TimeBuckets.HOUR)
        val days = hours / HOURS_PER_DAY
        val rest = (hours % HOURS_PER_DAY).toInt()
        return if (rest == 0) text(R.string.chart_duration_d, days) else text(R.string.chart_duration_dh, days, rest)
    }

    /** 四舍五入到整数个 [unit]。不是先加半个 [unit] 再除: 数很大时那样加会溢出。 */
    private fun rounded(value: Long, unit: Long): Long = value / unit + if (value % unit >= unit / 2) 1 else 0

    fun value(unit: ValueUnit, value: Long): String = when (unit) {
        ValueUnit.BYTES -> bytes(value)
        ValueUnit.DURATION -> duration(value)
    }

    /** 竖轴上的字。刻度都是整数，"1.0 MB"写成"1 MB"；0 不带单位。 */
    fun axis(unit: ValueUnit, value: Long): String = when {
        value <= 0 -> "0"
        unit == ValueUnit.DURATION -> duration(value)
        else -> ByteFormat.format(value).let { if (it.tenth == 0) it.copy(tenth = null).display() else it.display() }
    }

    // ---------------------------------------------------------------- 点一下以后显示的话

    /**
     * 时间线上的一个标记: 什么时候、前台还是后台、是哪些操作；有时长的再写持续了多久。
     *
     * 时间按离今天多远来写（"今天 09:00""周一 09:00"），和权限分区、提示的依据里同一次访问的写法一样。
     *
     * @param today 今天是哪一天（从 1970-01-01 起的第几天，按 [zone]）。
     * @param opLabel 操作的名称怎么写（和权限分区里的写法一样）。
     */
    fun access(mark: TimelineMark, today: Long, opLabel: (String) -> String): String {
        val ops = mark.ops.map(opLabel).distinct().joinToString(" · ")
        val line = text(
            if (mark.background) R.string.chart_reading_access_background else R.string.chart_reading_access_foreground,
            whenText.moment(mark.time, today, sentenceStart = true),
            ops,
        )
        return if (mark.durationMs > 0) text(R.string.chart_reading_access_lasted, line, duration(mark.durationMs)) else line
    }

    /**
     * 柱状图里的一天: 每个系列各是多少（隐藏的系列也写: 点的是这一天，不是某一段）。
     * 没有记录的那一天写"没有记录"，不写成 0。
     * 今天和昨天写"今天""昨天"，再早的写日期（和横轴上的写法一样）。
     *
     * @param today 今天是哪一天（从 1970-01-01 起的第几天，按 [zone]）。
     * @param series 每个系列的名称，和 [Bar.values] 一一对应。
     */
    fun bar(bar: Bar, today: Long, unit: ValueUnit, series: List<String>): String {
        val day = whenText.day(bar.day, today)
        return when {
            !bar.known -> text(R.string.chart_reading_bar_unknown, day)
            bar.values.size >= 2 && series.size >= 2 -> text(
                R.string.chart_reading_bar_two,
                day,
                series[0],
                value(unit, bar.values[0]),
                series[1],
                value(unit, bar.values[1]),
            )
            else -> text(R.string.chart_reading_bar_one, day, value(unit, bar.total))
        }
    }

    /** 比例条里的一段: 是什么、多少、占全部的百分之几。 */
    fun share(label: String, value: Long, total: Long, unit: ValueUnit = ValueUnit.BYTES): String =
        text(R.string.chart_reading_share, label, value(unit, value), Share.percent(value, total))

    // ---------------------------------------------------------------- 读屏用的摘要

    /** 读屏时念的整张时间线: 哪一段时间，每类数据在前台、后台各有几个标记。 */
    fun timelineSummary(window: TimeWindow, rows: List<TimelineRow>, category: (TimelineRow) -> String): String = text(
        R.string.chart_desc_timeline,
        date(dayOf(window.start)),
        date(dayOf(window.end - 1)),
        rows.joinToString(" ") { text(R.string.chart_desc_timeline_row, category(it), it.foreground, it.background) },
    )

    /** 读屏时念的整张柱状图: 哪几天，[totals] 是调用的地方写好的合计。 */
    fun barsSummary(firstDay: Long, lastDay: Long, totals: String): String =
        text(R.string.chart_desc_bars, date(firstDay), date(lastDay), totals)

    fun shareSummary(parts: String): String = text(R.string.chart_desc_share, parts)

    internal companion object {
        const val MINUTES_PER_HOUR = 60L
        const val HOURS_PER_DAY = 24L

        /** [longDuration] 里超过这么多小时的才写成几天几小时。 */
        const val DAYS_ABOVE_HOURS = 48L

        /** 当前语言里"几月几日"的写法（见 [WhenText.monthDayPattern]）。 */
        fun monthDayPattern(locale: Locale): String = WhenText.monthDayPattern(locale)
    }
}
