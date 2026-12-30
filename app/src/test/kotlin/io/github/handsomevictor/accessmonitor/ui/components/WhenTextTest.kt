package io.github.handsomevictor.accessmonitor.ui.components

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 时间怎么写成字: 离今天越近越短，同一年的不带年份。各个页面都用这一处，所以写法在这里测一遍就够。 */
@RunWith(AndroidJUnit4::class)
class WhenTextTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour

    /** 2026 年 6 月 15 日（星期一）12:00，UTC。 */
    private val now = 1_781_524_800_000L
    private val today = now / day

    /** 今天 0 点（UTC）。 */
    private val midnight = today * day

    private fun text(zone: ZoneId = ZoneOffset.UTC) = WhenText(ApplicationProvider.getApplicationContext<Context>().resources, zone)

    // 中英文里空格的写法不一样（窄空格），比较前统一掉。
    private fun String.plain() = replace('\u202f', ' ')

    @Test
    fun `今天和昨天 - 写今天、昨天加几点几分；放在句首时首字母大写`() {
        val text = text()
        assertEquals("today at 9:00 AM", text.moment(midnight + 9 * hour, today).plain())
        assertEquals("yesterday at 9:05 PM", text.moment(midnight - 3 * hour + 5 * minute, today).plain())
        assertEquals("Today at 9:00 AM", text.moment(midnight + 9 * hour, today, sentenceStart = true).plain())
        assertEquals("Yesterday at 9:05 PM", text.moment(midnight - 3 * hour + 5 * minute, today, sentenceStart = true).plain())
        // 今天的第一分钟和最后一分钟都还是今天。
        assertEquals("today at 12:00 AM", text.moment(midnight, today).plain())
        assertEquals("today at 11:59 PM", text.moment(midnight + day - minute, today).plain())
        assertEquals("yesterday at 11:59 PM", text.moment(midnight - minute, today).plain())
    }

    @Test
    fun `一周以内 - 写星期几；正好一周前同一个星期几会分不清，所以从那天起写日期`() {
        val text = text()
        assertEquals("Saturday at 9:00 AM", text.moment(midnight - 2 * day + 9 * hour, today).plain())
        assertEquals("Friday at 9:00 AM", text.moment(midnight - 3 * day + 9 * hour, today).plain())
        assertEquals("Tuesday at 9:00 AM", text.moment(midnight - 6 * day + 9 * hour, today).plain())
        assertEquals("Jun 8 at 9:00 AM", text.moment(midnight - 7 * day + 9 * hour, today).plain())
    }

    @Test
    fun `更早的 - 写日期；今年的不带年份，往年的带`() {
        val text = text()
        assertEquals("May 26 at 9:00 AM", text.moment(midnight - 20 * day + 9 * hour, today).plain())
        assertEquals("Jan 1 at 12:00 AM", text.moment(midnight - 165 * day, today).plain())
        assertEquals("Dec 31, 2025 at 11:59 PM", text.moment(midnight - 165 * day - minute, today).plain())
        assertEquals("Jun 15, 2025 at 9:00 AM", text.moment(midnight - 365 * day + 9 * hour, today).plain())
    }

    @Test
    fun `比今天还晚的（手机时钟改过）- 写日期，不写成今天或者星期几`() {
        val text = text()
        assertEquals("Jun 16 at 9:00 AM", text.moment(midnight + day + 9 * hour, today).plain())
        assertEquals("Jun 16", text.stamp(midnight + day + 9 * hour, today))
        assertEquals("Tuesday, June 16", text.header(today + 1, today))
    }

    @Test
    fun `列表行右边的短写法 - 今天只写几点，昨天、星期几、日期各写最短的`() {
        val text = text()
        assertEquals("9:00 AM", text.stamp(midnight + 9 * hour, today).plain())
        assertEquals("Yesterday", text.stamp(midnight - 3 * hour, today))
        assertEquals("Fri", text.stamp(midnight - 3 * day + 9 * hour, today))
        assertEquals("Jun 8", text.stamp(midnight - 7 * day + 9 * hour, today))
        assertEquals("Jun 15, 2025", text.stamp(midnight - 365 * day + 9 * hour, today))
    }

    @Test
    fun `只写是哪一天 - 今天、昨天，再早的写日期（这一周里的也写日期）；往年的带年份`() {
        val text = text()
        assertEquals("Today", text.day(today, today))
        assertEquals("Yesterday", text.day(today - 1, today))
        assertEquals("Jun 13", text.day(today - 2, today))
        assertEquals("Jun 3", text.day(today - 12, today))
        assertEquals("Dec 31, 2025", text.day(today - 166, today))
    }

    @Test
    fun `一个固定的日子 - 只写日期，今天也不写成今天；往年的带年份`() {
        val text = text()
        assertEquals("Jun 15", text.date(today, today))
        assertEquals("Jun 14", text.date(today - 1, today))
        assertEquals("Dec 31, 2025", text.date(today - 166, today))
    }

    @Test
    fun `按天分组的标题 - 今天、昨天，再早的写带星期的日期；今年的不带年份`() {
        val text = text()
        assertEquals("Today", text.header(today, today))
        assertEquals("Yesterday", text.header(today - 1, today))
        assertEquals("Friday, June 12", text.header(today - 3, today))
        assertEquals("Monday, June 8", text.header(today - 7, today))
        assertEquals("Sunday, June 15, 2025", text.header(today - 365, today))
    }

    @Test
    fun `今天是哪一天按给的时区算 - 同一个时刻在不同时区可以是今天也可以是昨天`() {
        // UTC 的 6 月 14 日 20:00，在上海已经是 15 日 04:00。
        val time = midnight - 4 * hour
        val utc = text()
        assertEquals("yesterday at 8:00 PM", utc.moment(time, utc.dayOf(now)).plain())
        val shanghai = text(ZoneId.of("Asia/Shanghai"))
        assertEquals(today, shanghai.dayOf(time))
        assertEquals("today at 4:00 AM", shanghai.moment(time, shanghai.dayOf(now)).plain())
        assertEquals("4:00 AM", shanghai.clock(time).plain())
    }

    @Test
    fun `今天由调用的地方给 - 同一个时刻，过了一天再算就成了昨天`() {
        val text = text()
        val time = midnight + 9 * hour
        assertEquals("today at 9:00 AM", text.moment(time, today).plain())
        assertEquals("yesterday at 9:00 AM", text.moment(time, today + 1).plain())
        assertEquals("Monday at 9:00 AM", text.moment(time, today + 3).plain())
        assertEquals("Jun 15 at 9:00 AM", text.moment(time, today + 30).plain())
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `中文 - 今天、昨天、周几、几月几日，往年的带年份`() {
        val text = text()
        assertEquals("今天 09:00", text.moment(midnight + 9 * hour, today).plain())
        assertEquals("昨天 21:05", text.moment(midnight - 3 * hour + 5 * minute, today).plain())
        assertEquals("周五 09:00", text.moment(midnight - 3 * day + 9 * hour, today).plain())
        assertEquals("6月8日 09:00", text.moment(midnight - 7 * day + 9 * hour, today).plain())
        assertEquals("2025年6月15日 09:00", text.moment(midnight - 365 * day + 9 * hour, today).plain())
        // 中文没有大小写: 放在句首也是一样的字。
        assertEquals("今天 09:00", text.moment(midnight + 9 * hour, today, sentenceStart = true).plain())
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `中文 - 短写法和分组标题`() {
        val text = text()
        assertEquals("09:00", text.stamp(midnight + 9 * hour, today).plain())
        assertEquals("昨天", text.stamp(midnight - 3 * hour, today))
        assertEquals("周五", text.stamp(midnight - 3 * day + 9 * hour, today))
        assertEquals("6月8日", text.stamp(midnight - 7 * day + 9 * hour, today))
        assertEquals("2025年6月15日", text.stamp(midnight - 365 * day + 9 * hour, today))
        assertEquals("今天", text.header(today, today))
        assertEquals("昨天", text.header(today - 1, today))
        assertEquals("6月12日星期五", text.header(today - 3, today))
        assertEquals("2025年6月15日星期日", text.header(today - 365, today))
    }

    @Test
    fun `几月几日的写法 - 跟着语言走，去掉年份`() {
        assertEquals("MMM d", WhenText.monthDayPattern(Locale.US))
        assertEquals("M月d日", WhenText.monthDayPattern(Locale.SIMPLIFIED_CHINESE))
        assertEquals("d MMM", WhenText.monthDayPattern(Locale.UK))
    }
}
