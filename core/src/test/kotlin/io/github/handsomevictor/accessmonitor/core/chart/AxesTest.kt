package io.github.handsomevictor.accessmonitor.core.chart

import io.github.handsomevictor.accessmonitor.core.testing.Generators
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.float
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneId

/** 坐标轴: 竖轴取哪些数、横轴的字怎么放、时间轴的刻度落在哪。 */
class AxesTest {

    private val minute = TimeBuckets.MINUTE
    private val hour = TimeBuckets.HOUR
    private val day = TimeBuckets.DAY

    // ---------------------------------------------------------------- 竖轴

    @Test
    fun `字节数的竖轴 - 最上面是念得出来的整数，中间一条是它的一半`() {
        assertEquals(ValueAxis(2, listOf(0, 1, 2)), ValueAxes.bytes(0))
        assertEquals(ValueAxis(2, listOf(0, 1, 2)), ValueAxes.bytes(-5))
        assertEquals(ValueAxis(2, listOf(0, 1, 2)), ValueAxes.bytes(2))
        assertEquals(ValueAxis(4, listOf(0, 2, 4)), ValueAxes.bytes(3))
        assertEquals(ValueAxis(1_000, listOf(0, 500, 1_000)), ValueAxes.bytes(1_000))
        assertEquals(ValueAxis(1_500_000, listOf(0, 750_000, 1_500_000)), ValueAxes.bytes(1_200_000))
        assertEquals(ValueAxis(500_000_000, listOf(0, 250_000_000, 500_000_000)), ValueAxes.bytes(483_000_000))
        assertEquals(ValueAxis(6_000_000_000, listOf(0, 3_000_000_000, 6_000_000_000)), ValueAxes.bytes(5_000_000_001))
    }

    @Test
    fun `时长的竖轴 - 取几分钟、几小时这样的数`() {
        assertEquals(ValueAxis(2 * minute, listOf(0, minute, 2 * minute)), ValueAxes.duration(0))
        assertEquals(ValueAxis(30 * minute, listOf(0, 15 * minute, 30 * minute)), ValueAxes.duration(25 * minute))
        assertEquals(ValueAxis(hour, listOf(0, 30 * minute, hour)), ValueAxes.duration(31 * minute))
        assertEquals(ValueAxis(4 * hour, listOf(0, 2 * hour, 4 * hour)), ValueAxes.duration(3 * hour + 1))
        assertEquals(ValueAxis(24 * hour, listOf(0, 12 * hour, 24 * hour)), ValueAxes.duration(24 * hour))
        // 一天不会超过 24 小时；真遇到了也不出错。
        assertEquals(ValueAxis(4 * day, listOf(0, 2 * day, 4 * day)), ValueAxes.duration(3 * day))
    }

    @Test
    fun `竖轴 - 按单位选；数大到没有更大的刻度时也不出错`() {
        assertEquals(ValueAxes.bytes(1_234), ValueAxes.of(ValueUnit.BYTES, 1_234))
        assertEquals(ValueAxes.duration(1_234), ValueAxes.of(ValueUnit.DURATION, 1_234))
        for (axis in listOf(ValueAxes.bytes(Long.MAX_VALUE), ValueAxes.duration(Long.MAX_VALUE))) {
            assertEquals(Long.MAX_VALUE, axis.top)
            assertEquals(listOf(0, Long.MAX_VALUE / 2, Long.MAX_VALUE), axis.ticks)
        }
    }

    @Test
    fun `PT-46 竖轴最上面不小于最大的数，也不会大出太多；数越大，最上面不会越小`() {
        PropTest.forAll(Arb.element(ValueUnit.entries), Generators.bytes, Generators.bytes) { unit, a, b ->
            val (small, large) = if (a <= b) a to b else b to a
            val axis = ValueAxes.of(unit, large)
            assertTrue(axis.top >= large)
            assertEquals(listOf(0L, axis.top / 2, axis.top), axis.ticks)
            assertTrue(ValueAxes.of(unit, small).top <= axis.top)
            // 字节数的一格取 1、1.5、2、2.5……: 最上面最多是最大的数的两倍（很小的数除外）。
            if (unit == ValueUnit.BYTES && large >= 2) assertTrue(axis.top <= large * 2, "$large → ${axis.top}")
        }
    }

    // ---------------------------------------------------------------- 横轴的字

    @Test
    fun `每隔几个画一个 - 放得下就每个都画，放不下就隔开`() {
        assertEquals(1, AxisLabels.step(slot = 60f, label = 40f, gap = 8f))
        assertEquals(2, AxisLabels.step(slot = 30f, label = 40f, gap = 8f))
        assertEquals(5, AxisLabels.step(slot = 10f, label = 40f, gap = 8f))
        // 位置之间没有距离、数不正常: 按每个都画算，重叠的由 place 去掉。
        assertEquals(1, AxisLabels.step(slot = 0f, label = 40f, gap = 8f))
        assertEquals(1, AxisLabels.step(slot = 10f, label = Float.NaN, gap = 8f))
        assertEquals(1, AxisLabels.step(slot = 10f, label = -100f, gap = 8f))
        assertEquals(Int.MAX_VALUE, AxisLabels.step(slot = 1e-30f, label = 1e30f, gap = 0f))
    }

    @Test
    fun `放标签 - 以位置为中心；靠边的往里挪；挤的时候留最右边的`() {
        // 三个都放得下。
        assertEquals(
            listOf(PlacedLabel(0, 30f), PlacedLabel(1, 130f), PlacedLabel(2, 230f)),
            AxisLabels.place(listOf(50f, 150f, 250f), listOf(40f, 40f, 40f), min = 0f, max = 300f, gap = 8f),
        )
        // 最右边的贴着边: 往里挪到不出界。
        assertEquals(listOf(PlacedLabel(0, 260f)), AxisLabels.place(listOf(295f), listOf(40f), 0f, 300f, 8f))
        // 最左边的贴着边。
        assertEquals(listOf(PlacedLabel(0, 0f)), AxisLabels.place(listOf(5f), listOf(40f), 0f, 300f, 8f))
        // 挤在一起: 从右往左，留最右边的。
        assertEquals(
            listOf(PlacedLabel(0, 80f), PlacedLabel(2, 130f)),
            AxisLabels.place(listOf(100f, 120f, 150f), listOf(40f, 40f, 40f), 0f, 300f, 8f),
        )
    }

    @Test
    fun `放标签 - 位置在外面的、比整条轴还宽的不画；个数对不上是参数错误`() {
        assertEquals(emptyList<PlacedLabel>(), AxisLabels.place(listOf(-10f, 310f), listOf(40f, 40f), 0f, 300f, 8f))
        assertEquals(emptyList<PlacedLabel>(), AxisLabels.place(listOf(150f), listOf(400f), 0f, 300f, 8f))
        assertEquals(emptyList<PlacedLabel>(), AxisLabels.place(listOf(Float.NaN), listOf(40f), 0f, 300f, 8f))
        assertEquals(emptyList<PlacedLabel>(), AxisLabels.place(emptyList(), emptyList(), 0f, 300f, 8f))
        assertThrows(IllegalArgumentException::class.java) { AxisLabels.place(listOf(1f), emptyList(), 0f, 300f, 8f) }
    }

    private data class Labels(val centres: List<Float>, val widths: List<Float>, val max: Float, val gap: Float)

    private val labels: Arb<Labels> = arbitrary {
        val max = Arb.float(50f, 1200f).bind()
        val count = Arb.int(0..40).bind()
        // 位置从小到大，有的在轴外面。
        val centres = Arb.list(Arb.float(-50f, max + 50f), count..count).bind().sorted()
        // 200% 字体下的标签可以比好几个位置加起来还宽。
        val widths = Arb.list(Arb.float(1f, 260f), count..count).bind()
        Labels(centres, widths, max, Arb.element(0f, 4f, 8f, 24f).bind())
    }

    @Test
    fun `PT-47 放下的标签互不重叠、都在轴的范围里、从左到右；最右边那个放得下的一定画了`() {
        PropTest.forAll(labels) { case ->
            val placed = AxisLabels.place(case.centres, case.widths, 0f, case.max, case.gap)
            for (label in placed) {
                assertTrue(label.left >= 0f && label.left + case.widths[label.index] <= case.max + 0.01f, "出界: $label")
            }
            for ((a, b) in placed.zipWithNext()) {
                assertTrue(a.index < b.index)
                assertTrue(a.left + case.widths[a.index] + case.gap <= b.left + 0.01f, "重叠: $a 和 $b")
            }
            val rightmost = case.centres.indices.lastOrNull { case.centres[it] in 0f..case.max && case.widths[it] <= case.max }
            assertEquals(rightmost, placed.lastOrNull()?.index)
        }
    }

    // ---------------------------------------------------------------- 时间轴的刻度

    private val utc = ZoneId.of("UTC")
    private val shanghai = ZoneId.of("Asia/Shanghai")

    /** 第 20000 天的零点（UTC）。 */
    private val base = 20_000 * day

    // ---------------------------------------------------------------- 间隔一样的标签

    /** [count] 个等距的候选，一格 [slot] 宽，每个标签 [width] 宽，轴从 0 到 count × slot。 */
    private fun even(count: Int, slot: Float, width: Float, gap: Float = 4f, anchor: Int = count - 1, widths: List<Float> = List(count) { width }) =
        AxisLabels.even(List(count) { slot * (it + 0.5f) }, widths, 0f, slot * count, gap, anchor)

    @Test
    fun `间隔一样的标签 - 放得下就每个都画；放不下就隔开，从最后一个往前数`() {
        assertEquals(listOf(0, 1, 2, 3), even(4, slot = 10f, width = 5f).map { it.index })
        // 一格 10 宽，一个标签连空要 24: 至少隔 3 个。
        assertEquals(listOf(2, 5, 8, 11, 14, 17, 20, 23, 26, 29), even(30, slot = 10f, width = 20f).map { it.index })
        assertEquals(emptyList<PlacedLabel>(), AxisLabels.even(emptyList(), emptyList(), 0f, 100f, 4f))
        assertEquals(listOf(PlacedLabel(0, 2.5f)), even(1, slot = 10f, width = 5f))
    }

    @Test
    fun `间隔一样的标签 - 最后一个往里挪以后挤掉了旁边的，就整体隔得更开，不会有的隔得近有的隔得远`() {
        // 一格 10 宽，标签 46 宽: 算出来隔 5 个。可是最后一个要往左挪 18，把前一个挤掉了。
        // 只按"从右往左挑不重叠的"会剩下 29、19、14、9、4 这样的轴；这里改成每隔 7 个。
        val placed = even(30, slot = 10f, width = 46f)
        assertEquals(listOf(1, 8, 15, 22, 29), placed.map { it.index })
        assertEquals(254f, placed.last().left)
    }

    @Test
    fun `间隔一样的标签 - 有宽有窄时按最宽的算`() {
        val widths = List(30) { if (it == 19) 46f else 30f }
        val placed = even(30, slot = 10f, width = 0f, widths = widths)
        val steps = placed.map { it.index }.zipWithNext { a, b -> b - a }.toSet()
        assertEquals(1, steps.size)
        assertEquals(29, placed.last().index)
    }

    @Test
    fun `间隔一样的标签 - 从指定的那一个数起，它在不在范围里都行`() {
        assertEquals(listOf(1, 4, 7), even(10, slot = 10f, width = 20f, anchor = 7).map { it.index })
        // 数起的那一个在右边看不见的地方（第 12 个）: 画的是 0、3、6、9。
        assertEquals(listOf(0, 3, 6, 9), even(10, slot = 10f, width = 20f, anchor = 12).map { it.index })
        assertEquals(listOf(2, 5, 8), even(10, slot = 10f, width = 20f, anchor = -1).map { it.index })
    }

    @Test
    fun `间隔一样的标签 - 一个都放不下、位置不是数、个数对不上`() {
        assertEquals(emptyList<PlacedLabel>(), even(5, slot = 10f, width = 500f))
        assertEquals(listOf(4), even(5, slot = 10f, width = 50f).map { it.index })
        assertEquals(emptyList<PlacedLabel>(), AxisLabels.even(listOf(Float.NaN, Float.NaN), listOf(5f, 5f), 0f, 100f, 4f))
        assertThrows(IllegalArgumentException::class.java) { val _ = AxisLabels.even(listOf(1f), emptyList(), 0f, 100f, 4f) }
    }

    private data class EvenCase(val count: Int, val slot: Float, val widths: List<Float>, val gap: Float, val anchor: Int)

    private val evenCases: Arb<EvenCase> = arbitrary {
        val count = Arb.int(1..60).bind()
        EvenCase(
            count = count,
            slot = Arb.int(1..80).bind().toFloat(),
            widths = Arb.list(Arb.int(0..300), count..count).bind().map { it.toFloat() },
            gap = Arb.int(0..40).bind().toFloat(),
            anchor = Arb.int(-5..count + 5).bind(),
        )
    }

    @Test
    fun `PT-55 间隔一样的标签互不重叠、都在轴的范围里、相邻两个隔的个数都一样`() {
        PropTest.forAll(evenCases) { case ->
            val max = case.slot * case.count
            val centres = List(case.count) { case.slot * (it + 0.5f) }
            val placed = AxisLabels.even(centres, case.widths, 0f, max, case.gap, case.anchor)
            for (label in placed) {
                assertTrue(label.left >= 0f && label.left + case.widths[label.index] <= max + 0.01f, "出界: $label")
            }
            for ((a, b) in placed.zipWithNext()) {
                assertTrue(a.index < b.index)
                assertTrue(a.left + case.widths[a.index] + case.gap <= b.left + 0.01f, "重叠: $a 和 $b")
            }
            // 相邻两个隔的个数都一样。
            val steps = placed.map { it.index }.zipWithNext { a, b -> b - a }.toSet()
            assertTrue(steps.size <= 1, "间隔不一样: ${placed.map { it.index }}")
        }
    }

    @Test
    fun `时间刻度 - 一天的范围取整点；零点标成一天的开头`() {
        val window = TimeWindow(base - 12 * hour, base + 12 * hour)
        // 最多 8 个: 24 小时每 3 小时一个。
        assertEquals(
            listOf(-12, -9, -6, -3, 0, 3, 6, 9).map { TimeTick(base + it * hour, dayStart = it == 0) },
            TimeTicks.pick(window, utc, maxCount = 8),
        )
        // 最多 4 个: 每 6 小时一个。
        assertEquals(listOf(-12L, -6L, 0L, 6L).map { base + it * hour }, TimeTicks.pick(window, utc, 4).map { it.time })
        // 最多 2 个: 每 12 小时一个。
        assertEquals(listOf(-12L, 0L).map { base + it * hour }, TimeTicks.pick(window, utc, 2).map { it.time })
    }

    @Test
    fun `时间刻度 - 几天的范围取每天的开头，从最后一天往前数`() {
        val window = TimeWindow(base - 7 * day + 5 * hour, base + 5 * hour)
        assertEquals((-6L..0L).map { TimeTick(base + it * day, dayStart = true) }, TimeTicks.pick(window, utc, 7))
        // 放不下 7 个: 每 2 天一个，今天的零点一定有。
        assertEquals(listOf(-6L, -4L, -2L, 0L).map { base + it * day }, TimeTicks.pick(window, utc, 4).map { it.time })
        // 30 天、最多 5 个: 每 7 天一个。
        val month = TimeWindow(base - 30 * day + 5 * hour, base + 5 * hour)
        assertEquals(listOf(-28L, -21L, -14L, -7L, 0L).map { base + it * day }, TimeTicks.pick(month, utc, 5).map { it.time })
    }

    @Test
    fun `时间刻度 - 按天取的时候个数另算，不受按小时的个数限制`() {
        val week = TimeWindow(base - 7 * day + 5 * hour, base + 5 * hour)
        // "几点几分"只放得下 2 个，日期放得下 4 个: 一周按天取，每 2 天一个，4 个都要。
        assertEquals(listOf(-6L, -4L, -2L, 0L).map { base + it * day }, TimeTicks.pick(week, utc, maxCount = 2, maxDays = 4).map { it.time })
        // 不另外给的话两种一样多。
        assertEquals(TimeTicks.pick(week, utc, 2, 2), TimeTicks.pick(week, utc, 2))
        // 按小时取得下的时候，按天的个数不起作用。
        val oneDay = TimeWindow(base - 12 * hour, base + 12 * hour)
        assertEquals(TimeTicks.pick(oneDay, utc, 4), TimeTicks.pick(oneDay, utc, 4, maxDays = 1))
        assertEquals(1, TimeTicks.pick(week, utc, 2, maxDays = 0).size)
    }

    @Test
    fun `时间刻度 - 一天的开头按给的时区算`() {
        val window = TimeWindow(base - 3 * day, base)
        val ticks = TimeTicks.pick(window, shanghai, 3)
        // 上海的零点是 UTC 的前一天 16 点。
        assertEquals(listOf(-3L, -2L, -1L).map { base + it * day + 16 * hour }, ticks.map { it.time })
        for (tick in ticks) assertEquals(0, Instant.ofEpochMilli(tick.time).atZone(shanghai).hour)
    }

    @Test
    fun `时间刻度 - 个数给得不对按 1 个算；范围太长时只留最近的几个`() {
        val window = TimeWindow(base - 7 * day, base)
        assertEquals(1, TimeTicks.pick(window, utc, 0).size)
        assertEquals(1, TimeTicks.pick(window, utc, -3).size)
        val years = TimeWindow(base - 9_000 * day, base)
        val ticks = TimeTicks.pick(years, utc, 3)
        assertEquals(3, ticks.size)
        // 最后一个是范围里最后一天的开头。
        assertEquals(base - day, ticks.last().time)
        assertEquals(448 * day, ticks[2].time - ticks[1].time)
    }

    private data class TickCase(val window: TimeWindow, val zone: ZoneId, val maxCount: Int, val maxDays: Int)

    private val tickCases: Arb<TickCase> = arbitrary {
        val start = Generators.time.bind()
        val span = Arb.element(hour, 5 * hour, day, 2 * day + 7 * minute, 7 * day, 30 * day, 90 * day).bind() + Arb.long(0L..hour).bind()
        val zone = Arb.element("UTC", "Asia/Shanghai", "Europe/Paris", "America/New_York", "Australia/Lord_Howe", "Asia/Kathmandu").bind()
        TickCase(TimeWindow(start, start + span), ZoneId.of(zone), Arb.int(1..12).bind(), Arb.int(1..12).bind())
    }

    @Test
    fun `PT-48 时间刻度都在范围里、从早到晚、不超过给的个数，并且落在当地的整点上`() {
        PropTest.forAll(tickCases) { case ->
            val ticks = TimeTicks.pick(case.window, case.zone, case.maxCount, case.maxDays)
            // 按小时取的不超过按小时的个数，按天取的不超过按天的个数。
            val most = if (ticks.all { it.dayStart }) maxOf(case.maxCount, case.maxDays) else case.maxCount
            assertTrue(ticks.size <= most, "太多: ${ticks.size} > $most")
            for (tick in ticks) {
                assertTrue(tick.time in case.window)
                val local = Instant.ofEpochMilli(tick.time).atZone(case.zone)
                assertEquals(0, local.minute * 60 + local.second)
                // 标成"一天的开头"的，正好是那一天最早的时刻。
                val dayStart = local.toLocalDate().atStartOfDay(case.zone).toInstant().toEpochMilli()
                assertEquals(tick.dayStart, tick.time == dayStart)
            }
            for ((a, b) in ticks.zipWithNext()) assertTrue(a.time < b.time)
        }
    }
}
