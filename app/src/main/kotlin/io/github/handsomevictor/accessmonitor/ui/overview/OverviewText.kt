package io.github.handsomevictor.accessmonitor.ui.overview

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.format.ByteFormat
import io.github.handsomevictor.accessmonitor.core.overview.TrafficRange
import io.github.handsomevictor.accessmonitor.ui.feed.FeedText
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * 总览页上的文字: 时间怎么写、流量那几句话怎么写。都是普通函数（不是 Composable），所以能直接测。
 *
 * 一条变化写成的那句话用动态页的那一套（[feed]），两个页面说的是同一句。
 *
 * @param resources 当前语言的资源。
 */
// 同一种语言下，同样的输入永远给出同样的文字；里面没有会变的状态。
@Stable
class OverviewText(private val resources: Resources) {

    val feed: FeedText = FeedText(resources)
    private val locale: Locale = resources.configuration.locales[0]
    private val shortDate: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale)
    private val dateTime: DateTimeFormatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale)

    private fun text(@StringRes id: Int, vararg args: Any): String = resources.getString(id, *args)

    /**
     * "上次检查"的时间: 今天和昨天写成"今天 10:32"，再早的写日期和时间。
     *
     * 写的是时刻，不写"几分钟前": 页面不定时重画，"几分钟前"放一会儿就不对了。
     *
     * @param day [time] 是哪一天，[today] 是今天（都是从 1970-01-01 起的第几天，按手机的时区）。
     */
    fun checked(time: Long, day: Long, today: Long): String = when (day) {
        today -> text(R.string.overview_time_today, feed.clock(time))
        today - 1 -> text(R.string.overview_time_yesterday, feed.clock(time))
        else -> moment(time)
    }

    /** 一条变化右边的时间，要短: 今天的写几点几分，昨天的写"昨天"，再早的写日期。 */
    fun stamp(time: Long, day: Long, today: Long): String = when (day) {
        today -> feed.clock(time)
        today - 1 -> text(R.string.feed_yesterday)
        else -> shortDate.format(LocalDate.ofEpochDay(day))
    }

    /** 日期加几点几分，按当前语言和时区。 */
    fun moment(time: Long): String = dateTime.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))

    /** 流量排行里一行的摘要: 后台用了多少，占它全部流量的百分之几。 */
    fun traffic(row: TrafficRowUi): String = text(R.string.overview_traffic_row, ByteFormat.format(row.background).toString(), row.percent)

    /** 流量排行里一行的名称。几个 App 的流量记在一起时，写其中一个的名称，再说另外还有几个。 */
    fun trafficName(row: TrafficRowUi): String =
        if (row.others == 0) row.appName else resources.getQuantityString(R.plurals.overview_traffic_shared, row.others, row.appName, row.others)

    /**
     * 流量卡片最下面那句话: 这些数是从什么时候算起的。
     *
     * - 记录开始得比统计范围晚: 说记录从什么时候才开始（不然 30 天的数其实只有几天，会让人以为是 30 天的）。
     * - 24 小时那一档: 流量按天记，说清楚实际从什么时候算起、比 24 小时多。
     */
    fun trafficNote(range: TrafficRange, since: Long, recordedSince: Long?): String = when {
        recordedSince != null -> text(R.string.overview_traffic_since_partial, moment(recordedSince))
        range == TrafficRange.DAY -> text(R.string.overview_traffic_day_note, moment(since))
        else -> text(R.string.overview_traffic_since, moment(since))
    }
}
