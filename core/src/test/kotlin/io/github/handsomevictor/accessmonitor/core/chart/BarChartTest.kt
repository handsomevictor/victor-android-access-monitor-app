package io.github.handsomevictor.accessmonitor.core.chart

import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.UsageDay
import io.github.handsomevictor.accessmonitor.core.overview.Overview
import io.github.handsomevictor.accessmonitor.core.overview.TrafficRange
import io.github.handsomevictor.accessmonitor.core.testing.Generators
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.float
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.orNull
import io.kotest.property.arbitrary.set
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId

class BarChartTest {

    private val minute = TimeBuckets.MINUTE
    private val hour = TimeBuckets.HOUR
    private val day = TimeBuckets.DAY
    private val utc = ZoneId.of("UTC")
    private val shanghai = ZoneId.of("Asia/Shanghai")

    /** 第 20000 天（UTC）的中午。 */
    private val today = 20_000 * day
    private val now = today + 12 * hour

    private fun net(
        dayOffset: Long,
        network: NetworkType = NetworkType.WIFI,
        foreground: Long = 0,
        background: Long = 0,
    ) = NetUsage(
        uid = 10_001,
        startTime = today + dayOffset * day,
        endTime = today + (dayOffset + 1) * day,
        network = network,
        rxForeground = foreground,
        rxBackground = background,
    )

    private fun used(start: Long, foregroundMs: Long, serviceMs: Long = 0, lastUsed: Long? = null) =
        UsageDay("com.example.chat", start, start + day, foregroundMs, serviceMs, lastUsed)

    // ---------------------------------------------------------------- 流量

    @Test
    fun `流量 - 从哪一天开始，和总览页的算法一样`() {
        assertEquals(today - 6 * day, BarCharts.trafficSince(now, 7))
        assertEquals(today, BarCharts.trafficSince(now, 1))
        assertEquals(Overview.trafficSince(now, TrafficRange.MONTH), BarCharts.trafficSince(now, TrafficRange.MONTH.days))
        // 1970 年以前的时间也向下取整到一天的开头。
        assertEquals(-day, BarCharts.trafficSince(-1, 1))
    }

    @Test
    fun `流量 - 一天一根柱，今天也有；后台是系列 0，前台是系列 1`() {
        val since = BarCharts.trafficSince(now, 7)
        val data = BarCharts.traffic(
            listOf(
                net(0, foreground = 300, background = 100),
                net(0, NetworkType.MOBILE, foreground = 20, background = 5),
                net(-6, background = 7),
                // 范围之外的不算。
                net(-7, foreground = 999),
                net(1, foreground = 999),
            ),
            since,
            now,
            TrafficSplit.GROUND,
            recordedSince = since,
        )
        assertEquals(TimeWindow(today - 6 * day, today + day), data.window)
        assertEquals(2, data.seriesCount)
        assertEquals(7, data.bars.size)
        assertEquals((19_994L..20_000L).toList(), data.bars.map { it.day })
        assertEquals(listOf(7L, 0L), data.bars.first().values)
        assertEquals(listOf(105L, 320L), data.bars.last().values)
        assertEquals(425L, data.bars.last().total)
        assertEquals(listOf(112L, 320L), data.totals)
        assertEquals(432L, data.total)
        assertFalse(data.isEmpty)
        assertTrue(data.bars.all { it.known })
    }

    @Test
    fun `流量 - 按网络分时移动网络是系列 0，Wi-Fi 是系列 1，合计不变`() {
        val usage = listOf(
            net(0, NetworkType.WIFI, foreground = 300, background = 100),
            net(0, NetworkType.MOBILE, foreground = 20, background = 5),
        )
        val since = BarCharts.trafficSince(now, 7)
        val network = BarCharts.traffic(usage, since, now, TrafficSplit.NETWORK, since)
        assertEquals(listOf(25L, 400L), network.bars.last().values)
        assertEquals(BarCharts.traffic(usage, since, now, TrafficSplit.GROUND, since).total, network.total)
    }

    @Test
    fun `流量 - 存档开始之前的那几天标成没有记录；一点存档都没有时每天都是`() {
        val since = BarCharts.trafficSince(now, 7)
        val partial = BarCharts.traffic(emptyList(), since, now, TrafficSplit.GROUND, recordedSince = today - 2 * day)
        assertEquals(listOf(false, false, false, false, true, true, true), partial.bars.map { it.known })
        assertTrue(partial.isEmpty)
        val none = BarCharts.traffic(emptyList(), since, now, TrafficSplit.GROUND, recordedSince = null)
        assertTrue(none.bars.none { it.known })
    }

    @Test
    fun `流量 - 负数当成 0，加起来超出范围时取最大值`() {
        val since = BarCharts.trafficSince(now, 1)
        val data = BarCharts.traffic(
            listOf(
                NetUsage(1, today, today + day, NetworkType.WIFI, rxForeground = -5, txForeground = 3, rxBackground = Long.MAX_VALUE, txBackground = 9),
                NetUsage(1, today, today + day, NetworkType.WIFI, rxBackground = Long.MAX_VALUE),
            ),
            since,
            now,
            TrafficSplit.GROUND,
            since,
        )
        assertEquals(listOf(Long.MAX_VALUE, 3L), data.bars.single().values)
        assertEquals(Long.MAX_VALUE, data.bars.single().total)
        assertEquals(Long.MAX_VALUE, data.total)
        val network = BarCharts.traffic(
            listOf(NetUsage(1, today, today + day, NetworkType.MOBILE, rxForeground = Long.MAX_VALUE, rxBackground = Long.MAX_VALUE)),
            since,
            now,
            TrafficSplit.NETWORK,
            since,
        )
        assertEquals(listOf(Long.MAX_VALUE, 0L), network.bars.single().values)
    }

    @Test
    fun `时间段是空的或者太长是参数错误`() {
        assertThrows(IllegalArgumentException::class.java) { BarCharts.traffic(emptyList(), now, now - day, TrafficSplit.GROUND, null) }
        assertThrows(IllegalArgumentException::class.java) { BarCharts.usage(emptyList(), now, now - day, utc, null) }
        assertThrows(IllegalArgumentException::class.java) { BarCharts.traffic(emptyList(), 0, Long.MAX_VALUE, TrafficSplit.GROUND, null) }
    }

    // ---------------------------------------------------------------- 使用时长

    @Test
    fun `使用时长 - 按当地的天一根柱，记录算在它开始的那一天`() {
        // 上海比 UTC 早 8 小时: UTC 中午是上海的 20 点。
        val since = BarCharts.usageSince(now, 7, shanghai)
        assertEquals(today - 6 * day - 8 * hour, since)
        val localToday = today - 8 * hour
        val data = BarCharts.usage(
            listOf(
                used(localToday, 25 * minute),
                used(localToday + hour, 5 * minute),
                used(localToday - 3 * day, 2 * hour),
                used(localToday - 9 * day, 9 * hour),
                used(localToday + day, 9 * hour),
            ),
            since,
            now,
            shanghai,
            recordedSince = localToday - 4 * day,
        )
        assertEquals(1, data.seriesCount)
        assertEquals(7, data.bars.size)
        assertEquals(TimeWindow(since, localToday + day), data.window)
        assertEquals(listOf(0L, 0L, 0L, 2 * hour, 0L, 0L, 30 * minute), data.bars.map { it.values.single() })
        // 上海的今天是第 20000 天（UTC 的 20000 天中午时，上海也是同一个日期）。
        assertEquals(20_000L, data.bars.last().day)
        assertEquals(listOf(false, false, true, true, true, true, true), data.bars.map { it.known })
        assertEquals(2 * hour + 30 * minute, data.total)
    }

    @Test
    fun `使用时长 - 一点存档都没有时每天都是没有记录；负数的时长当成 0`() {
        val since = BarCharts.usageSince(now, 2, utc)
        val data = BarCharts.usage(listOf(used(today, -5)), since, now, utc, recordedSince = null)
        assertEquals(listOf(0L, 0L), data.bars.map { it.total })
        assertTrue(data.bars.none { it.known })
        assertTrue(data.isEmpty)
    }

    @Test
    fun `使用情况合计 - 打开过几天、一共多久、前台服务多久、最近一次打开`() {
        val since = BarCharts.usageSince(now, 7, utc)
        val totals = BarCharts.usageTotals(
            listOf(
                used(today, 25 * minute, serviceMs = hour, lastUsed = now - hour),
                used(today + hour, 5 * minute),
                used(today - 2 * day, 0, serviceMs = 2 * hour, lastUsed = now - 2 * day),
                used(today - 3 * day, 2 * hour, lastUsed = now + day),
                used(today - 30 * day, 9 * hour, lastUsed = now - 30 * day),
            ),
            since,
            now,
            utc,
        )
        // 今天的两段算一天；只有前台服务的那天不算打开过。
        assertEquals(UsageTotals(daysUsed = 2, foregroundMs = 2 * hour + 30 * minute, serviceMs = 3 * hour, lastUsed = now - hour), totals)
        val none = BarCharts.usageTotals(emptyList(), since, now, utc)
        assertEquals(UsageTotals(0, 0, 0, null), none)
        assertNull(none.lastUsed)
    }

    // ---------------------------------------------------------------- 怎么画

    private val week = BarCharts.traffic(
        listOf(
            net(-6, foreground = 1_000, background = 3_000),
            net(-3, foreground = 500_000_000, background = 0),
            net(0, foreground = 40, background = 60),
        ),
        BarCharts.trafficSince(now, 7),
        now,
        TrafficSplit.GROUND,
        BarCharts.trafficSince(now, 7),
    )

    @Test
    fun `画 - 每根柱按时间摆，系列从下往上叠，数值是 0 的不占一段`() {
        val plot = BarCharts.plot(week, week.window, emptySet(), ValueUnit.BYTES)
        assertEquals(7, plot.bars.size)
        assertEquals(ValueAxis(500_000_000, listOf(0, 250_000_000, 500_000_000)), plot.axis)
        val first = plot.bars.first()
        assertEquals(0, first.index)
        assertEquals(0f, first.from)
        assertEquals(1f / 7, first.to, 1e-6f)
        assertEquals(listOf(BarSegment(0, 0, 3_000), BarSegment(1, 3_000, 4_000)), first.segments)
        assertEquals(4_000L, first.top)
        assertEquals(listOf(BarSegment(1, 0, 500_000_000)), plot.bars[3].segments)
        assertEquals(emptyList<BarSegment>(), plot.bars[1].segments)
        assertEquals(0L, plot.bars[1].top)
        assertEquals(1f, plot.bars.last().to)
    }

    @Test
    fun `画 - 隐藏一个系列以后剩下的从 0 叠起，竖轴跟着变小`() {
        val plot = BarCharts.plot(week, week.window, setOf(1), ValueUnit.BYTES)
        assertEquals(listOf(BarSegment(0, 0, 3_000)), plot.bars.first().segments)
        assertEquals(emptyList<BarSegment>(), plot.bars[3].segments)
        assertEquals(ValueAxis(3_000, listOf(0, 1_500, 3_000)), plot.axis)
        // 全都隐藏: 没有一段，竖轴是最小的。
        val nothing = BarCharts.plot(week, week.window, setOf(0, 1), ValueUnit.BYTES)
        assertTrue(nothing.bars.all { it.segments.isEmpty() })
        assertEquals(2L, nothing.axis.top)
    }

    @Test
    fun `画 - 放大以后只有看得见的柱，竖轴按它们里最高的定`() {
        val visible = TimeWindow(today - day - 12 * hour, today + day)
        val plot = BarCharts.plot(week, visible, emptySet(), ValueUnit.BYTES)
        // 只露出一半的那一天也算；正好从结尾开始的不算。
        assertEquals(listOf(4, 5, 6), plot.bars.map { it.index })
        assertTrue(plot.bars.first().from < 0f)
        assertEquals(ValueAxis(100, listOf(0, 50, 100)), plot.axis)
        val one = BarCharts.plot(week, TimeWindow(today - 3 * day, today - 2 * day), emptySet(), ValueUnit.BYTES)
        assertEquals(listOf(3), one.bars.map { it.index })
    }

    @Test
    fun `点中 - 点一根柱的那一列就算，图外面不算`() {
        assertEquals(0, BarCharts.hit(week, week.window, 0f))
        assertEquals(3, BarCharts.hit(week, week.window, 0.5f))
        assertEquals(6, BarCharts.hit(week, week.window, 1f))
        assertEquals(-1, BarCharts.hit(week, week.window, -0.01f))
        assertEquals(-1, BarCharts.hit(week, week.window, 1.01f))
        assertEquals(-1, BarCharts.hit(week, week.window, Float.NaN))
        // 放大以后按现在看的时间算。
        assertEquals(5, BarCharts.hit(week, TimeWindow(today - 2 * day, today), 0.75f))
    }

    // ---------------------------------------------------------------- 比例

    @Test
    fun `比例 - 占多少、百分之几`() {
        assertEquals(0.25f, Share.fraction(1, 4))
        assertEquals(0f, Share.fraction(0, 4))
        assertEquals(0f, Share.fraction(3, 0))
        assertEquals(0f, Share.fraction(-3, 4))
        assertEquals(1f, Share.fraction(9, 4))
        assertEquals(25, Share.percent(1, 4))
        assertEquals(0, Share.percent(0, 4))
        assertEquals(0, Share.percent(3, 0))
        assertEquals(100, Share.percent(4, 4))
        assertEquals(100, Share.percent(9, 4))
        // 有一点的最少写 1，没到全部的最多写 99。
        assertEquals(1, Share.percent(1, 1_000_000))
        assertEquals(99, Share.percent(999_999, 1_000_000))
    }

    // ---------------------------------------------------------------- 性质

    /** 加起来超出范围时取最大值，和被测的代码说好的一样。 */
    private fun sum(values: List<Long>): Long = values.fold(0L) { total, value ->
        val next = total + value
        if (next < 0) Long.MAX_VALUE else next
    }

    private data class TrafficCase(val usage: List<NetUsage>, val now: Long, val days: Int, val recordedSince: Long?)

    private val trafficCases: Arb<TrafficCase> = arbitrary {
        val now = Generators.time.bind()
        val days = Arb.element(1, 2, 7, 30).bind()
        val times = Arb.long((now - 35 * day)..(now + 2 * day))
        TrafficCase(
            usage = Arb.list(Generators.netUsage(times = times), 0..40).bind(),
            now = now,
            days = days,
            recordedSince = times.orNull(0.2).bind(),
        )
    }

    @Test
    fun `PT-51 流量分到每一天以后不丢不多 - 每个系列的合计等于范围里的记录加起来，两种分法的总数一样`() {
        PropTest.forAll(trafficCases, Arb.enum<TrafficSplit>()) { case, split ->
            val since = BarCharts.trafficSince(case.now, case.days)
            val data = BarCharts.traffic(case.usage, since, case.now, split, case.recordedSince)
            assertEquals(case.days, data.bars.size)
            assertEquals(since, data.window.start)
            assertTrue(case.now in data.window)
            for ((a, b) in data.bars.zipWithNext()) assertEquals(a.end, b.start)
            val within = case.usage.filter { it.startTime in data.window }
            val expected = when (split) {
                TrafficSplit.GROUND -> listOf(
                    sum(within.flatMap { listOf(it.rxBackground, it.txBackground) }),
                    sum(within.flatMap { listOf(it.rxForeground, it.txForeground) }),
                )
                TrafficSplit.NETWORK -> listOf(
                    sum(within.filter { it.network == NetworkType.MOBILE }.map { it.total }),
                    sum(within.filter { it.network == NetworkType.WIFI }.map { it.total }),
                )
            }
            assertEquals(expected, data.totals)
            assertEquals(sum(expected), data.total)
            assertEquals(data.total, sum(data.bars.map { it.total }))
            for (bar in data.bars) {
                assertEquals(case.recordedSince != null && bar.start >= case.recordedSince, bar.known)
                assertTrue(bar.values.all { it >= 0 })
            }
        }
    }

    @Test
    fun `PT-52 使用时长分到每一天以后不丢不多 - 换哪个时区合计都等于范围里的记录加起来`() {
        val zones = Arb.element("UTC", "Asia/Shanghai", "Europe/Paris", "America/New_York", "Pacific/Kiritimati").let { names ->
            arbitrary { ZoneId.of(names.bind()) }
        }
        val cases = arbitrary {
            val now = Generators.time.bind()
            Triple(now, Arb.element(1, 7, 30).bind(), Arb.list(Generators.usageDay(times = Arb.long((now - 35 * day)..(now + 2 * day))), 0..30).bind())
        }
        PropTest.forAll(cases, zones) { (now, days, list), zone ->
            val since = BarCharts.usageSince(now, days, zone)
            val data = BarCharts.usage(list, since, now, zone, recordedSince = since)
            assertEquals(days, data.bars.size)
            assertTrue(now in data.window)
            for ((a, b) in data.bars.zipWithNext()) {
                assertEquals(a.end, b.start)
                assertEquals(a.day + 1, b.day)
            }
            val within = list.filter { it.startTime in data.window }
            assertEquals(within.sumOf { it.foregroundMs }, data.total)
            assertTrue(data.bars.all { it.known })
            // 合计那一行和图用的是同一批记录（图多算了今天剩下的时间里的，合计只到现在）。
            val totals = BarCharts.usageTotals(list, since, now, zone)
            assertTrue(totals.foregroundMs <= data.total)
            assertTrue(totals.daysUsed <= data.bars.count { it.total > 0 })
            assertTrue(totals.lastUsed == null || totals.lastUsed <= now)
        }
    }

    private data class PlotCase(val data: BarChartData, val visible: TimeWindow, val hidden: Set<Int>)

    private val plotCases: Arb<PlotCase> = arbitrary {
        val case = trafficCases.bind()
        val data = BarCharts.traffic(case.usage, BarCharts.trafficSince(case.now, case.days), case.now, Arb.enum<TrafficSplit>().bind(), case.recordedSince)
        val start = Arb.long(data.window.start..(data.window.end - hour)).bind()
        val visible = TimeWindow(start, Arb.long((start + hour)..data.window.end).bind())
        PlotCase(data, visible, Arb.set(Arb.int(0..1), 0..2).bind())
    }

    @Test
    fun `PT-53 柱里各段从 0 往上首尾相接，加起来等于没隐藏的系列之和；竖轴不比最高的柱矮；只画看得见的柱`() {
        PropTest.forAll(plotCases, Arb.enum<ValueUnit>()) { case, unit ->
            val plot = BarCharts.plot(case.data, case.visible, case.hidden, unit)
            val expected = case.data.bars.indices.filter { index ->
                val bar = case.data.bars[index]
                bar.start < case.visible.end && bar.end > case.visible.start
            }
            assertEquals(expected, plot.bars.map { it.index })
            for (placed in plot.bars) {
                val bar = case.data.bars[placed.index]
                var base = 0L
                for (segment in placed.segments) {
                    assertEquals(base, segment.from)
                    assertTrue(segment.to > segment.from)
                    assertFalse(segment.series in case.hidden)
                    assertEquals(sum(listOf(base, bar.values[segment.series])), segment.to)
                    base = segment.to
                }
                assertEquals(sum(bar.values.filterIndexed { series, _ -> series !in case.hidden }), placed.top)
                assertTrue(placed.top <= plot.axis.top)
                assertTrue(placed.from < placed.to && placed.from < 1f && placed.to > 0f)
                assertEquals(bar.known, placed.known)
            }
        }
    }

    @Test
    fun `PT-54 点中的柱一定在现在看的时间里，并且就是盖住那个位置的那一根`() {
        PropTest.forAll(plotCases, Arb.float(-0.2f, 1.2f)) { case, x ->
            val index = BarCharts.hit(case.data, case.visible, x)
            if (x.isNaN() || x < 0f || x > 1f) {
                assertEquals(-1, index)
            } else {
                // 现在看的时间在整段之内，每个位置上都有一根柱。
                val bar = case.data.bars[index]
                assertTrue(bar.start < case.visible.end && bar.end > case.visible.start)
                assertTrue(case.visible.timeAt(x) in bar.start until bar.end)
                assertTrue(BarCharts.plot(case.data, case.visible, emptySet(), ValueUnit.BYTES).bars.any { it.index == index })
            }
        }
    }
}
