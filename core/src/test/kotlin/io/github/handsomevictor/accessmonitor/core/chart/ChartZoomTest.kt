package io.github.handsomevictor.accessmonitor.core.chart

import io.github.handsomevictor.accessmonitor.core.testing.Generators
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.double
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.filter
import io.kotest.property.arbitrary.long
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class ChartZoomTest {

    private val day = TimeBuckets.DAY
    private val hour = TimeBuckets.HOUR
    private val full = TimeWindow(100 * day, 107 * day)

    // ---------------------------------------------------------------- 一段时间

    @Test
    fun `一段时间 - 长度、在不在里面、位置和时间互相换算`() {
        assertEquals(7 * day, full.span)
        assertTrue(100 * day in full)
        assertFalse(107 * day in full)
        assertEquals(0f, full.fraction(100 * day))
        assertEquals(0.5f, full.fraction(100 * day + 84 * hour))
        assertEquals(1f, full.fraction(107 * day))
        assertTrue(full.fraction(99 * day) < 0f)
        assertEquals(100 * day, full.timeAt(0f))
        assertEquals(100 * day + 84 * hour, full.timeAt(0.5f))
        // 结尾不属于这段时间: 最右边对应的是最后一毫秒。
        assertEquals(107 * day - 1, full.timeAt(1f))
        assertEquals(107 * day - 1, full.timeAt(5f))
        assertEquals(100 * day, full.timeAt(-1f))
        assertEquals(100 * day, full.timeAt(Float.NaN))
    }

    @Test
    fun `一段时间 - 和一个时间点、另一段时间有没有重叠`() {
        assertTrue(full.overlaps(100 * day, 100 * day))
        assertTrue(full.overlaps(99 * day, 100 * day))
        assertFalse(full.overlaps(98 * day, 99 * day))
        assertFalse(full.overlaps(107 * day, 108 * day))
        assertTrue(full.overlaps(106 * day, 200 * day))
    }

    @Test
    fun `一段时间 - 空的、反的、长得超出范围的都不行`() {
        assertThrows(IllegalArgumentException::class.java) { TimeWindow(5, 5) }
        assertThrows(IllegalArgumentException::class.java) { TimeWindow(6, 5) }
        assertThrows(IllegalArgumentException::class.java) { TimeWindow(Long.MIN_VALUE, Long.MAX_VALUE) }
    }

    @Test
    fun `范围 - 24 小时、7 天、30 天`() {
        assertEquals(listOf(day, 7 * day, 30 * day), ChartRange.entries.map { it.span })
    }

    // ---------------------------------------------------------------- 缩放

    @Test
    fun `放大两倍 - 以中间为中心，看到的时间减半`() {
        val zoomed = ChartZoom.zoom(full, full, factor = 2.0, focus = 0.5, minSpan = hour)
        assertEquals(TimeWindow(100 * day + 42 * hour, 100 * day + 126 * hour), zoomed)
        assertTrue(ChartZoom.isZoomed(full, zoomed))
        assertFalse(ChartZoom.isZoomed(full, full))
    }

    @Test
    fun `放大 - 以右边为中心时右边不动`() {
        val zoomed = ChartZoom.zoom(full, full, factor = 7.0, focus = 1.0, minSpan = hour)
        assertEquals(TimeWindow(106 * day, 107 * day), zoomed)
    }

    @Test
    fun `缩小 - 不会比整段还长；再放大也不会比最短的还短`() {
        val zoomed = ChartZoom.zoom(full, full, factor = 2.0, focus = 0.0, minSpan = hour)
        assertEquals(full, ChartZoom.zoom(full, zoomed, factor = 0.1, focus = 0.5, minSpan = hour))
        assertEquals(hour, ChartZoom.zoom(full, zoomed, factor = 1e9, focus = 0.5, minSpan = hour).span)
        // 最短的长度比整段还长时，就是整段。
        assertEquals(full, ChartZoom.zoom(full, zoomed, factor = 4.0, focus = 0.5, minSpan = 30 * day))
    }

    @Test
    fun `缩放 - 倍数或中心不是正常的数时不变`() {
        val zoomed = TimeWindow(101 * day, 103 * day)
        for (factor in listOf(0.0, -2.0, Double.NaN)) assertEquals(zoomed, ChartZoom.zoom(full, zoomed, factor, 0.5, hour))
        assertEquals(ChartZoom.zoom(full, zoomed, 2.0, 0.5, hour), ChartZoom.zoom(full, zoomed, 2.0, Double.NaN, hour))
    }

    @Test
    fun `拖动 - 往前往后挪，到头了停在边上`() {
        val zoomed = TimeWindow(102 * day, 104 * day)
        assertEquals(TimeWindow(103 * day, 105 * day), ChartZoom.pan(full, zoomed, day))
        assertEquals(TimeWindow(101 * day, 103 * day), ChartZoom.pan(full, zoomed, -day))
        assertEquals(TimeWindow(105 * day, 107 * day), ChartZoom.pan(full, zoomed, 30 * day))
        assertEquals(TimeWindow(100 * day, 102 * day), ChartZoom.pan(full, zoomed, Long.MIN_VALUE))
        assertEquals(TimeWindow(105 * day, 107 * day), ChartZoom.pan(full, zoomed, Long.MAX_VALUE))
        // 没放大时拖不动。
        assertEquals(full, ChartZoom.pan(full, full, day))
    }

    @Test
    fun `拖动 - 整段时间贴着能表示的最大和最小时间时也不会算错`() {
        val late = TimeWindow(Long.MAX_VALUE - 10, Long.MAX_VALUE)
        assertEquals(TimeWindow(Long.MAX_VALUE - 4, Long.MAX_VALUE), ChartZoom.pan(late, TimeWindow(Long.MAX_VALUE - 6, Long.MAX_VALUE - 2), 10))
        val early = TimeWindow(Long.MIN_VALUE, Long.MIN_VALUE + 10)
        assertEquals(TimeWindow(Long.MIN_VALUE, Long.MIN_VALUE + 4), ChartZoom.pan(early, TimeWindow(Long.MIN_VALUE + 2, Long.MIN_VALUE + 6), -10))
    }

    @Test
    fun `收进整段 - 超出去的挪回来，太长的缩短，太短的放长`() {
        assertEquals(TimeWindow(100 * day, 102 * day), ChartZoom.fit(full, TimeWindow(90 * day, 92 * day), hour))
        assertEquals(TimeWindow(105 * day, 107 * day), ChartZoom.fit(full, TimeWindow(110 * day, 112 * day), hour))
        assertEquals(full, ChartZoom.fit(full, TimeWindow(0, 500 * day), hour))
        assertEquals(TimeWindow(101 * day, 101 * day + hour), ChartZoom.fit(full, TimeWindow(101 * day, 101 * day + 1), hour))
    }

    // ---------------------------------------------------------------- 性质

    private data class Case(val full: TimeWindow, val visible: TimeWindow, val minSpan: Long)

    /** 一段最长 60 天的时间，和一个随便的"现在看的"时间段（可能超出去、可能太长或太短）。 */
    private val cases: Arb<Case> = arbitrary {
        val start = Generators.time.bind()
        val full = TimeWindow(start, start + Arb.long(1L..60 * day).bind())
        val from = Arb.long((full.start - 5 * day)..(full.end + 5 * day)).bind()
        val visible = TimeWindow(from, from + Arb.long(1L..70 * day).bind())
        Case(full, visible, Arb.element(1L, 1000L, hour, 3 * day, 90 * day).bind())
    }

    private val factors: Arb<Double> = Arb.element(0.01, 0.5, 0.9, 1.0, 1.1, 2.0, 8.0, 1e6, 0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)

    private fun assertInside(case: Case, result: TimeWindow) {
        assertTrue(result.start >= case.full.start && result.end <= case.full.end, "超出了整段: $result 不在 ${case.full} 里")
        val least = case.minSpan.coerceIn(1, case.full.span)
        assertTrue(result.span in least..case.full.span, "长度不对: ${result.span}")
    }

    @Test
    fun `PT-44 缩放和拖动的结果永远在整段时间之内，长度不短于最短、不长于整段`() {
        PropTest.forAll(cases, factors, Arb.double(-0.5, 1.5)) { case, factor, focus ->
            assertInside(case, ChartZoom.fit(case.full, case.visible, case.minSpan))
            assertInside(case, ChartZoom.zoom(case.full, case.visible, factor, focus, case.minSpan))
        }
        PropTest.forAll(cases, Arb.long(-90 * day..90 * day)) { case, delta ->
            val before = ChartZoom.fit(case.full, case.visible, minSpan = 1)
            val after = ChartZoom.pan(case.full, case.visible, delta)
            assertInside(case.copy(minSpan = 1), after)
            // 拖动不改变长度；往后拖不会往前走。
            assertEquals(before.span, after.span)
            assertTrue(if (delta >= 0) after.start >= before.start else after.start <= before.start)
        }
    }

    @Test
    fun `PT-45 缩放时中心位置上的时间不变（没碰到边界时）；倍数是 1 时什么都不变`() {
        PropTest.forAll(cases, Arb.element(0.5, 0.8, 1.25, 2.0, 5.0), Arb.double(0.0, 1.0).filter { !it.isNaN() }) { case, factor, focus ->
            val before = ChartZoom.fit(case.full, case.visible, case.minSpan)
            assertEquals(before, ChartZoom.zoom(case.full, before, 1.0, focus, case.minSpan))
            val after = ChartZoom.zoom(case.full, before, factor, focus, case.minSpan)
            val touchesEdge = after.start == case.full.start || after.end == case.full.end
            if (!touchesEdge) {
                val anchorBefore = before.start + before.span * focus
                val anchorAfter = after.start + after.span * focus
                // 取整到毫秒，最多差一两毫秒。
                assertTrue(abs(anchorBefore - anchorAfter) <= 2.0, "中心挪了: $anchorBefore → $anchorAfter")
            }
            // 放大不会让看到的时间变长，缩小不会变短。
            assertTrue(if (factor >= 1) after.span <= before.span else after.span >= before.span)
        }
    }
}
