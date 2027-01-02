package io.github.handsomevictor.accessmonitor.ui.components

import android.content.res.Resources
import androidx.compose.runtime.Stable
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.time.DayDistance
import java.text.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 把一个时刻写成人看的样子。各个页面上的时间都从这里出，写法才一样。
 *
 * 离今天越近写得越短（见 [DayDistance]）: "今天 09:00""昨天 09:00""周一 09:00"，再早的写"6月3日 09:00"，
 * 不在今年的才带年份。
 *
 * "今天"是哪一天由调用的地方给（算这一屏内容的那一刻），这里不看钟: 页面不定时重画，
 * 文字和它旁边的数据是同一个时刻算出来的，放着不动也不会自己变错。
 *
 * 不是 Composable，所以可以直接在测试里用，也可以在 `remember` 里用。
 *
 * @param resources 当前语言的资源。
 * @param zone 时间按哪个时区写。
 */
// 同一种语言、同一个时区下，同样的输入永远给出同样的文字；里面没有会变的状态。
@Stable
class WhenText(private val resources: Resources, private val zone: ZoneId = ZoneId.systemDefault()) {

    private val locale: Locale = resources.configuration.locales[0]
    private val clock: DateFormat = DateFormat.getTimeInstance(DateFormat.SHORT, locale).apply { timeZone = TimeZone.getTimeZone(zone) }
    private val clockSeconds: DateFormat = DateFormat.getTimeInstance(DateFormat.MEDIUM, locale).apply { timeZone = TimeZone.getTimeZone(zone) }
    private val monthDay: DateTimeFormatter = DateTimeFormatter.ofPattern(monthDayPattern(locale), locale)
    private val fullDate: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    private val weekdayDate: DateTimeFormatter = DateTimeFormatter.ofPattern(withoutYear(locale, FormatStyle.FULL), locale)
    private val fullWeekdayDate: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale)

    /** 星期几写全称还是简称。英文放在句子里写全称才通顺（"Monday at 9:00 AM"）；中文的简称（"周一"）就是平常的说法。 */
    private val weekday: TextStyle = if (locale.language == Locale.ENGLISH.language) TextStyle.FULL else TextStyle.SHORT

    /** [time] 是哪一天（按 [zone]，从 1970-01-01 起的第几天）。 */
    fun dayOf(time: Long): Long = Instant.ofEpochMilli(time).atZone(zone).toLocalDate().toEpochDay()

    /** 几点几分。 */
    fun clock(time: Long): String = clock.format(Date(time))

    /** 几点几分几秒。和 [clock] 一样跟着系统的 12 / 24 小时制。 */
    fun clockSeconds(time: Long): String = clockSeconds.format(Date(time))

    /** 几月几日，不带年份。 */
    fun monthDay(day: Long): String = monthDay.format(LocalDate.ofEpochDay(day))

    /**
     * 哪一天加几点几分: "今天 09:00""昨天 09:00""周一 09:00""6月3日 09:00""2025年6月3日 09:00"。
     *
     * @param today 今天是哪一天（和 [dayOf] 同一种算法）。
     * @param sentenceStart 这段文字放在一句话的开头，或者单独成行。英文里"today""yesterday"这时首字母大写。
     * @param day [time] 是哪一天。调用的地方已经算好了就传进来，和它别处用的是同一个数。
     */
    fun moment(time: Long, today: Long, sentenceStart: Boolean = false, day: Long = dayOf(time)): String {
        val clock = clock(time)
        val text = when (DayDistance.of(day, today)) {
            DayDistance.TODAY -> resources.getString(R.string.when_today, clock)
            DayDistance.YESTERDAY -> resources.getString(R.string.when_yesterday, clock)
            DayDistance.THIS_WEEK -> resources.getString(R.string.when_day_clock, weekdayOf(day, weekday), clock)
            DayDistance.THIS_YEAR -> resources.getString(R.string.when_day_clock, monthDay(day), clock)
            DayDistance.OTHER_YEAR -> resources.getString(R.string.when_day_clock, fullDate.format(LocalDate.ofEpochDay(day)), clock)
        }
        return if (sentenceStart) text.replaceFirstChar { it.titlecase(locale) } else text
    }

    /**
     * 只写是哪一天，不带几点: "今天""昨天"，再早的写"6月3日"，不在今年的才带年份。
     *
     * 放在一句话的开头，或者单独成行（英文里"Today""Yesterday"首字母大写）。
     * 这一周里的也写日期，不写星期几: 它用在图表下面，图表横轴上写的就是日期，两处要对得上。
     */
    fun day(day: Long, today: Long): String = when (DayDistance.of(day, today)) {
        DayDistance.TODAY -> resources.getString(R.string.feed_today)
        DayDistance.YESTERDAY -> resources.getString(R.string.feed_yesterday)
        else -> date(day, today)
    }

    /** 一个日期: "6月3日"，不在今年的才带年份。不写"今天""昨天": 用在"安装于…"这类说一个固定日子的地方。 */
    fun date(day: Long, today: Long): String = when (DayDistance.of(day, today)) {
        DayDistance.OTHER_YEAR -> fullDate.format(LocalDate.ofEpochDay(day))
        else -> monthDay(day)
    }

    /**
     * 列表行右边的时间，要短: 今天的写几点几分，昨天的写"昨天"，这一周里的写星期几，再早的写日期。
     */
    fun stamp(time: Long, today: Long, day: Long = dayOf(time)): String {
        return when (DayDistance.of(day, today)) {
            DayDistance.TODAY -> clock(time)
            DayDistance.YESTERDAY -> resources.getString(R.string.feed_yesterday)
            DayDistance.THIS_WEEK -> weekdayOf(day, TextStyle.SHORT)
            DayDistance.THIS_YEAR -> monthDay(day)
            DayDistance.OTHER_YEAR -> fullDate.format(LocalDate.ofEpochDay(day))
        }
    }

    /**
     * 一组记录的标题: 是哪一天。"今天""昨天"，再早的写带星期的日期；同一年的不写年份。
     */
    fun header(day: Long, today: Long): String = when (DayDistance.of(day, today)) {
        DayDistance.TODAY -> resources.getString(R.string.feed_today)
        DayDistance.YESTERDAY -> resources.getString(R.string.feed_yesterday)
        DayDistance.THIS_WEEK, DayDistance.THIS_YEAR -> weekdayDate.format(LocalDate.ofEpochDay(day))
        DayDistance.OTHER_YEAR -> fullWeekdayDate.format(LocalDate.ofEpochDay(day))
    }

    private fun weekdayOf(day: Long, style: TextStyle): String = LocalDate.ofEpochDay(day).dayOfWeek.getDisplayName(style, locale)

    companion object {
        /**
         * 当前语言里"几月几日"的写法: 取这种语言的日期格式，去掉年份和它旁边的分隔符。
         * "y年M月d日"变成"M月d日"，"MMM d, y"变成"MMM d"，"d MMM y"变成"d MMM"。
         */
        fun monthDayPattern(locale: Locale): String = withoutYear(locale, FormatStyle.MEDIUM)

        /** 这种语言里 [style] 这一档的日期写法，去掉年份。[FormatStyle.FULL] 那一档带星期。 */
        internal fun withoutYear(locale: Locale, style: FormatStyle): String {
            val full = DateTimeFormatterBuilder.getLocalizedDateTimePattern(style, null, IsoChronology.INSTANCE, locale)
            return full.replace(Regex("""[\s,./-]*y+年?[\s,./-]*"""), " ").trim().ifEmpty { "M-d" }
        }
    }
}
