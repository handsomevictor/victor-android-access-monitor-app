package io.github.handsomevictor.accessmonitor.core.time

import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.long
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DayDistanceTest {

    private fun day(year: Int, month: Int, dayOfMonth: Int): Long = LocalDate.of(year, month, dayOfMonth).toEpochDay()

    private val today = day(2026, 6, 15)

    @Test
    fun `今天、昨天、这一周、今年、别的年份`() {
        assertEquals(DayDistance.TODAY, DayDistance.of(today, today))
        assertEquals(DayDistance.YESTERDAY, DayDistance.of(today - 1, today))
        assertEquals(DayDistance.THIS_WEEK, DayDistance.of(today - 2, today))
        assertEquals(DayDistance.THIS_WEEK, DayDistance.of(today - 6, today))
        assertEquals(DayDistance.THIS_YEAR, DayDistance.of(day(2026, 1, 1), today))
        assertEquals(DayDistance.OTHER_YEAR, DayDistance.of(day(2025, 12, 31), today))
    }

    @Test
    fun `7 天前和今天是同一个星期几 - 不写星期几，写日期`() {
        assertEquals(DayDistance.THIS_YEAR, DayDistance.of(today - 7, today))
    }

    @Test
    fun `跨年的头几天 - 昨天和这一周照样算，不因为换了年份就写完整日期`() {
        val newYear = day(2026, 1, 2)
        assertEquals(DayDistance.YESTERDAY, DayDistance.of(day(2026, 1, 1), newYear))
        assertEquals(DayDistance.THIS_WEEK, DayDistance.of(day(2025, 12, 30), newYear))
        assertEquals(DayDistance.OTHER_YEAR, DayDistance.of(day(2025, 12, 26), newYear))
    }

    @Test
    fun `在今天之后的日子（时钟被改过） - 不写成今天或昨天，写日期`() {
        assertEquals(DayDistance.THIS_YEAR, DayDistance.of(today + 1, today))
        assertEquals(DayDistance.THIS_YEAR, DayDistance.of(today + 3, today))
        assertEquals(DayDistance.OTHER_YEAR, DayDistance.of(day(2027, 1, 1), today))
    }

    @Test
    fun `任意两个日子都分得出来，不抛异常，并且和相差的天数对得上`() {
        PropTest.forAll(Arb.long(), Arb.long()) { day, now ->
            val distance = DayDistance.of(day, now)
            // 差得很远的两个数相减会溢出，溢出的不比。
            val ago = runCatching { Math.subtractExact(now, day) }.getOrNull()
            when (distance) {
                DayDistance.TODAY -> assertEquals(0L, ago)
                DayDistance.YESTERDAY -> assertEquals(1L, ago)
                DayDistance.THIS_WEEK -> assertEquals(true, ago != null && ago in 2..DayDistance.WEEKDAY_DAYS)
                DayDistance.THIS_YEAR, DayDistance.OTHER_YEAR -> assertEquals(true, ago == null || ago !in 0..DayDistance.WEEKDAY_DAYS)
            }
        }
        PropTest.forAll(Arb.long(-200_000L..200_000L), Arb.long(-400L..400L)) { now, back ->
            val distance = DayDistance.of(now - back, now)
            val sameYear = LocalDate.ofEpochDay(now - back).year == LocalDate.ofEpochDay(now).year
            val expected = when {
                back == 0L -> DayDistance.TODAY
                back == 1L -> DayDistance.YESTERDAY
                back in 2..6 -> DayDistance.THIS_WEEK
                sameYear -> DayDistance.THIS_YEAR
                else -> DayDistance.OTHER_YEAR
            }
            assertEquals(expected, distance)
        }
    }
}
