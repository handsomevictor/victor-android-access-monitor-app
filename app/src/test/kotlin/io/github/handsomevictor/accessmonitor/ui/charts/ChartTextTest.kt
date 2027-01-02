package io.github.handsomevictor.accessmonitor.ui.charts

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.chart.Bar
import io.github.handsomevictor.accessmonitor.core.chart.TimeTick
import io.github.handsomevictor.accessmonitor.core.chart.TimeWindow
import io.github.handsomevictor.accessmonitor.core.chart.TimelineMark
import io.github.handsomevictor.accessmonitor.core.chart.TimelineRow
import io.github.handsomevictor.accessmonitor.core.chart.ValueUnit
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.ui.charts.ChartSamples.DAY
import io.github.handsomevictor.accessmonitor.ui.charts.ChartSamples.HOUR
import io.github.handsomevictor.accessmonitor.ui.charts.ChartSamples.MINUTE
import io.github.handsomevictor.accessmonitor.ui.charts.ChartSamples.NOW
import io.github.handsomevictor.accessmonitor.ui.charts.ChartSamples.TODAY
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 图表上的字: 日期、时间、数值、点一下以后显示的话、读屏用的摘要。中英文各查一遍。 */
@RunWith(AndroidJUnit4::class)
class ChartTextTest {

    private fun text(zone: ZoneId = ZoneOffset.UTC) = ChartText(ApplicationProvider.getApplicationContext<Context>().resources, zone)

    // 时间里的空格在新的系统上是窄空格，比较前统一掉。
    private fun String.plain() = replace('\u202f', ' ')

    private val today = TODAY / DAY
    private val gb = 1_000_000_000L
    private fun mark(time: Long, background: Boolean, vararg ops: String, end: Long = time) = TimelineMark(time, end, background, ops.toList(), inferred = true)
    private fun bar(values: List<Long>, known: Boolean = true) = Bar(today, TODAY, TODAY + DAY, values, known)

    @Test
    fun `日期只写月和日，不带年；时间按手机的时区`() {
        assertEquals("Jun 15", text().date(today))
        assertEquals("12:00 PM", text().clock(NOW).plain())
        assertEquals("Jun 15 12:00 PM", text().moment(NOW).plain())
        // 同一个时刻，在东八区是晚上 8 点；过了当地的半夜就是第二天。
        val shanghai = text(ZoneId.of("Asia/Shanghai"))
        assertEquals("8:00 PM", shanghai.clock(NOW).plain())
        assertEquals("Jun 16 2:00 AM", shanghai.moment(NOW + 6 * HOUR).plain())
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 日期和时间`() {
        assertEquals("6月15日", text().date(today))
        assertEquals("6月15日 12:00", text().moment(NOW).plain())
    }

    @Test
    fun `月日的写法是从各个语言自己的日期写法里去掉年得来的`() {
        assertEquals("MMM d", ChartText.monthDayPattern(Locale.US))
        assertEquals("d MMM", ChartText.monthDayPattern(Locale.UK))
        assertEquals("M月d日", ChartText.monthDayPattern(Locale.SIMPLIFIED_CHINESE))
        assertEquals("dd.MM", ChartText.monthDayPattern(Locale.GERMANY))
    }

    @Test
    fun `时间轴的刻度 - 一天的开头写日期，别的写几点`() {
        assertEquals("Jun 15", text().tick(TimeTick(TODAY, dayStart = true)))
        assertEquals("6:00 AM", text().tick(TimeTick(TODAY + 6 * HOUR, dayStart = false)).plain())
    }

    @Test
    fun `现在看的是哪一段 - 不到两天写到几点，再长的只写日期`() {
        assertEquals("Jun 8 to Jun 15", text().caption(TimeWindow(NOW - 7 * DAY, NOW + 1)))
        assertEquals("Jun 14 12:00 PM to Jun 15 12:00 PM", text().caption(TimeWindow(NOW - DAY, NOW + 1)).plain())
        assertEquals("Jun 9 to Jun 15", text().caption(today - 6, today))
    }

    @Test
    fun `时长 - 按分钟四舍五入；不到一分钟的不写成 0`() {
        val text = text()
        assertEquals("0\u00a0min", text.duration(0))
        assertEquals("under 1\u00a0min", text.duration(1))
        assertEquals("under 1\u00a0min", text.duration(59_999))
        assertEquals("1\u00a0min", text.duration(MINUTE))
        assertEquals("45\u00a0min", text.duration(45 * MINUTE + 20_000))
        assertEquals("1\u00a0h", text.duration(59 * MINUTE + 40_000))
        assertEquals("2\u00a0h 5\u00a0min", text.duration(2 * HOUR + 5 * MINUTE))
        assertEquals("30\u00a0h", text.duration(30 * HOUR))
        assertEquals("0\u00a0min", text.duration(-5))
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 时长`() {
        val text = text()
        assertEquals("不到 1\u00a0分钟", text.duration(30_000))
        assertEquals("45\u00a0分钟", text.duration(45 * MINUTE))
        assertEquals("2\u00a0小时", text.duration(2 * HOUR))
        assertEquals("2\u00a0小时 5\u00a0分钟", text.duration(2 * HOUR + 5 * MINUTE))
    }

    @Test
    fun `可能有好几天的时长 - 48 小时以内和平常一样；超过了写几天几小时，整天的不写 0 小时`() {
        val text = text()
        assertEquals("0\u00a0min", text.longDuration(0))
        assertEquals("under 1\u00a0min", text.longDuration(1))
        assertEquals("2\u00a0h 5\u00a0min", text.longDuration(2 * HOUR + 5 * MINUTE))
        assertEquals("30\u00a0h", text.longDuration(30 * HOUR))
        assertEquals("47\u00a0h 59\u00a0min", text.longDuration(48 * HOUR - MINUTE))
        // 正好 48 小时，和四舍五入以后还是 48 小时的: 不算超过。
        assertEquals("48\u00a0h", text.longDuration(48 * HOUR))
        assertEquals("48\u00a0h", text.longDuration(48 * HOUR + 29_999))
        // 多 1 分钟就算超过；按小时四舍五入，整天的只写几天。
        assertEquals("2\u00a0d", text.longDuration(48 * HOUR + 30_000))
        assertEquals("2\u00a0d", text.longDuration(48 * HOUR + MINUTE))
        assertEquals("2\u00a0d", text.longDuration(48 * HOUR + 29 * MINUTE))
        assertEquals("2\u00a0d 1\u00a0h", text.longDuration(48 * HOUR + 30 * MINUTE))
        assertEquals("2\u00a0d 23\u00a0h", text.longDuration(3 * DAY - 31 * MINUTE))
        // 差不到半小时满一天的进成整天，不写成"2 天 24 小时"。
        assertEquals("3\u00a0d", text.longDuration(3 * DAY - 30 * MINUTE))
        assertEquals("3\u00a0d", text.longDuration(3 * DAY))
        assertEquals("40\u00a0d 2\u00a0h", text.longDuration(40 * DAY + 2 * HOUR))
        assertEquals("365\u00a0d", text.longDuration(365 * DAY))
        // 很大的数照样算得对，不会溢出成别的数。
        assertEquals("106751991167\u00a0d 7\u00a0h", text.longDuration(Long.MAX_VALUE))
        assertEquals("2562047788015\u00a0h 13\u00a0min", text.duration(Long.MAX_VALUE))
        assertEquals("0\u00a0min", text.longDuration(-5))
        // 平常的时长不变: 不写成几天。
        assertEquals("962\u00a0h", text.duration(40 * DAY + 2 * HOUR))
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 可能有好几天的时长`() {
        val text = text()
        assertEquals("48\u00a0小时", text.longDuration(48 * HOUR))
        assertEquals("2\u00a0天", text.longDuration(48 * HOUR + MINUTE))
        assertEquals("40\u00a0天 2\u00a0小时", text.longDuration(40 * DAY + 2 * HOUR))
        assertEquals("2\u00a0小时 5\u00a0分钟", text.longDuration(2 * HOUR + 5 * MINUTE))
    }

    @Test
    fun `竖轴上的字 - 0 不带单位，整数不带小数`() {
        val text = text()
        assertEquals("0", text.axis(ValueUnit.BYTES, 0))
        assertEquals("1\u00a0KB", text.axis(ValueUnit.BYTES, 1_000))
        assertEquals("1.5\u00a0GB", text.axis(ValueUnit.BYTES, gb * 3 / 2))
        assertEquals("6\u00a0GB", text.axis(ValueUnit.BYTES, 6 * gb))
        assertEquals("0", text.axis(ValueUnit.DURATION, 0))
        assertEquals("30\u00a0min", text.axis(ValueUnit.DURATION, 30 * MINUTE))
        assertEquals("2\u00a0h", text.axis(ValueUnit.DURATION, 2 * HOUR))
    }

    @Test
    fun `点一下标记 - 什么时候、前台还是后台、是什么；有时长的写持续了多久`() {
        val text = text()
        val label = { op: String -> op.substringAfter(':') }
        assertEquals("Today at 9:00 AM, while you weren't using it (background): camera", text.access(mark(TODAY + 9 * HOUR, true, "android:camera"), today, label).plain())
        assertEquals(
            "Yesterday at 8:30 PM, while you were using it: fine_location · coarse_location",
            text.access(mark(TODAY - DAY + 20 * HOUR + 30 * MINUTE, false, "android:fine_location", "android:coarse_location"), today, label).plain(),
        )
        // 同一个名字的操作只写一次。
        assertEquals("Today at 9:00 AM, while you were using it: x", text.access(mark(TODAY + 9 * HOUR, false, "a:x", "b:x"), today, label).plain())
        assertEquals(
            "Today at 9:00 AM, while you were using it: camera Lasted 12\u00a0min.",
            text.access(mark(TODAY + 9 * HOUR, false, "android:camera", end = TODAY + 9 * HOUR + 12 * MINUTE), today, label).plain(),
        )
    }

    @Test
    fun `点一下标记 - 这一周里的写星期几，再早的写日期`() {
        val label = { op: String -> op.substringAfter(':') }
        assertEquals(
            "Friday at 9:00 AM, while you were using it: camera",
            text().access(mark(TODAY - 3 * DAY + 9 * HOUR, false, "android:camera"), today, label).plain(),
        )
        assertEquals(
            "May 26 at 9:00 AM, while you were using it: camera",
            text().access(mark(TODAY - 20 * DAY + 9 * HOUR, false, "android:camera"), today, label).plain(),
        )
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 点一下标记`() {
        val label = { _: String -> "相机" }
        assertEquals("今天 09:00，你没在用它时（后台）：相机", text().access(mark(TODAY + 9 * HOUR, true, "android:camera"), today, label).plain())
        assertEquals(
            "今天 09:00，你在用它时：相机。持续了 12\u00a0分钟。",
            text().access(mark(TODAY + 9 * HOUR, false, "android:camera", end = TODAY + 9 * HOUR + 12 * MINUTE), today, label).plain(),
        )
    }

    @Test
    fun `点一下柱子 - 每个系列各是多少；没有记录的那一天不写成 0`() {
        val text = text()
        val ground = listOf("While you weren't using it (background)", "While you were using it")
        assertEquals("Today: While you weren't using it (background) 1.0\u00a0KB, While you were using it 5.0\u00a0GB", text.bar(bar(listOf(1_000, 5 * gb)), today, ValueUnit.BYTES, ground))
        assertEquals("Today: While you weren't using it (background) 0\u00a0B, While you were using it 0\u00a0B", text.bar(bar(listOf(0, 0)), today, ValueUnit.BYTES, ground))
        assertEquals("Today: no record", text.bar(bar(listOf(0, 0), known = false), today, ValueUnit.BYTES, ground))
        assertEquals("Today: 1\u00a0h 30\u00a0min", text.bar(bar(listOf(90 * MINUTE)), today, ValueUnit.DURATION, listOf("On screen")))
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 点一下柱子`() {
        val ground = listOf("后台", "前台")
        assertEquals("今天：后台 1.0\u00a0KB，前台 5.0\u00a0GB", text().bar(bar(listOf(1_000, 5 * gb)), today, ValueUnit.BYTES, ground))
        assertEquals("今天：没有记录", text().bar(bar(listOf(0, 0), known = false), today, ValueUnit.BYTES, ground))
        assertEquals("今天：1\u00a0小时 30\u00a0分钟", text().bar(bar(listOf(90 * MINUTE)), today, ValueUnit.DURATION, listOf("在屏幕上")))
    }

    @Test
    fun `比例条的一段 - 不是 0 的不写成百分之零，不是全部的不写成百分之百`() {
        val text = text()
        assertEquals("While you weren't using it (background): 1.0\u00a0KB, 1% of the total", text.share("While you weren't using it (background)", 1_000, 5 * gb))
        assertEquals("While you were using it: 5.0\u00a0GB, 99% of the total", text.share("While you were using it", 5 * gb - 1_000, 5 * gb))
        assertEquals("While you weren't using it (background): 0\u00a0B, 0% of the total", text.share("While you weren't using it (background)", 0, 5 * gb))
        assertEquals("On screen: 30\u00a0min, 50% of the total", text.share("On screen", 30 * MINUTE, HOUR, ValueUnit.DURATION))
    }

    @Test
    fun `读屏用的摘要`() {
        val text = text()
        val row = TimelineRow(DataCategory.CAMERA, listOf(mark(NOW - HOUR, true, "android:camera"), mark(NOW - 2 * HOUR, false, "android:camera"), mark(NOW - 3 * HOUR, false, "android:camera")))
        assertEquals(
            "Access timeline, Jun 8 to Jun 15. Camera: while you were using it 2, in the background 1.",
            text.timelineSummary(TimeWindow(NOW - 7 * DAY, NOW + 1), listOf(row)) { "Camera" },
        )
        assertEquals("Bar chart by day, Jun 9 to Jun 15. 2.4 GB in total", text.barsSummary(today - 6, today, "2.4 GB in total"))
        assertEquals("Share bar. a, b", text.shareSummary("a, b"))
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 摘要`() {
        val row = TimelineRow(DataCategory.CAMERA, listOf(mark(NOW - HOUR, true, "android:camera")))
        assertEquals("访问时间线，6月8日 到 6月15日。相机：你在用它时 0 次，后台 1 次。", text().timelineSummary(TimeWindow(NOW - 7 * DAY, NOW + 1), listOf(row)) { "相机" })
        assertEquals("6月9日 到 6月15日", text().caption(today - 6, today))
    }
}
