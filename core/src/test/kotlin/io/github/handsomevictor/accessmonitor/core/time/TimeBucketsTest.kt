package io.github.handsomevictor.accessmonitor.core.time

import io.github.handsomevictor.accessmonitor.core.testing.Generators
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.pair
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId

class TimeBucketsTest {

    private data class Case(
        val start: Long,
        val end: Long,
        val buckets: List<TimeBucket>,
        val samples: List<Pair<Long, Long>>,
    )

    private val zones = listOf("UTC", "Asia/Shanghai", "Europe/Paris", "America/New_York", "Australia/Lord_Howe")
        .map { ZoneId.of(it) }

    /** 一段最长 60 天的时间，切成固定长度的桶或自然日，再配上一些带时间的数值（有的落在范围外）。 */
    private val cases: Arb<Case> = arbitrary {
        val start = Generators.time.bind()
        val end = start + Arb.long(0L..60 * TimeBuckets.DAY).bind()
        val size = Arb.element(TimeBuckets.HOUR, 2 * TimeBuckets.HOUR, TimeBuckets.DAY, 7 * TimeBuckets.DAY, 0L).bind()
        val buckets = if (size == 0L) {
            TimeBuckets.days(start, end, Arb.element(zones).bind())
        } else {
            TimeBuckets.fixed(start, end, size)
        }
        val times = Arb.long((start - 3 * TimeBuckets.DAY)..(end + 3 * TimeBuckets.DAY))
        Case(start, end, buckets, Arb.list(Arb.pair(times, Arb.long(0L..1_000_000L)), 0..40).bind())
    }

    @Test
    fun `PT-19 桶首尾相接、不重叠、不遗漏，并且盖住整个时间段`() {
        PropTest.forAll(cases) { case ->
            if (case.end <= case.start) {
                assertEquals(emptyList<TimeBucket>(), case.buckets)
            } else {
                assertTrue(case.buckets.first().start <= case.start)
                assertTrue(case.buckets.last().end >= case.end)
                // 没有多余的桶: 第一个桶包含起点，最后一个桶包含终点前的最后一毫秒。
                assertTrue(case.start in case.buckets.first())
                assertTrue(case.end - 1 in case.buckets.last())
                for (bucket in case.buckets) assertTrue(bucket.start < bucket.end)
                for ((a, b) in case.buckets.zipWithNext()) assertEquals(a.end, b.start)
            }
        }
    }

    @Test
    fun `PT-19 分桶前后的总量相等`() {
        PropTest.forAll(cases) { case ->
            val sums = TimeBuckets.sum(case.buckets, case.samples, { it.first }, { it.second })
            assertEquals(case.buckets.size, sums.size)
            val covered = case.buckets.firstOrNull()?.let { first -> first.start until case.buckets.last().end }
            val expected = case.samples.filter { covered != null && it.first in covered }.sumOf { it.second }
            assertEquals(expected, sums.sum())
            // 每个数值都加到了包含它的那个桶里。
            for ((index, bucket) in case.buckets.withIndex()) {
                assertEquals(case.samples.filter { it.first in bucket }.sumOf { it.second }, sums[index])
            }
        }
    }

    @Test
    fun `任意参数要么给出结果，要么报参数错误`() {
        val sizes = Arb.element(1L, 1000L, TimeBuckets.HOUR, TimeBuckets.DAY, Long.MAX_VALUE, 0L, -1L)
        PropTest.forAll(Generators.anyTime, Generators.anyTime, sizes) { start, end, size ->
            try {
                TimeBuckets.fixed(start, end, size)
            } catch (_: IllegalArgumentException) {
            }
            try {
                TimeBuckets.days(start, end, ZoneId.of("Asia/Shanghai"))
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun `固定长度的桶对齐到整点`() {
        val hour = TimeBuckets.HOUR
        assertEquals(
            listOf(TimeBucket(0, hour), TimeBucket(hour, 2 * hour), TimeBucket(2 * hour, 3 * hour)),
            TimeBuckets.fixed(start = 1, end = 2 * hour + 1, size = hour),
        )
        assertEquals(listOf(TimeBucket(0, hour)), TimeBuckets.fixed(0, hour, hour))
        assertEquals(listOf(TimeBucket(-hour, 0)), TimeBuckets.fixed(-1, 0, hour))
    }

    @Test
    fun `换夏令时的那天不是 24 小时`() {
        val paris = ZoneId.of("Europe/Paris")
        // 2026-03-29 巴黎拨快一小时。取 3 月 28 日中午到 3 月 30 日中午（UTC）。
        val start = 1_774_699_200_000L
        val days = TimeBuckets.days(start, start + 2 * TimeBuckets.DAY, paris)
        assertEquals(listOf(24L, 23L, 24L), days.map { (it.end - it.start) / TimeBuckets.HOUR })
    }

    @Test
    fun `参数不对时报错`() {
        assertThrows(IllegalArgumentException::class.java) { TimeBuckets.fixed(0, 10, 0) }
        assertThrows(IllegalArgumentException::class.java) { TimeBuckets.fixed(0, 10, -5) }
        assertThrows(IllegalArgumentException::class.java) { TimeBuckets.fixed(0, 1_000_000, 1) }
        assertThrows(IllegalArgumentException::class.java) { TimeBuckets.fixed(Long.MIN_VALUE, Long.MAX_VALUE, 1) }
        assertThrows(IllegalArgumentException::class.java) { TimeBuckets.fixed(Long.MIN_VALUE + 1, Long.MIN_VALUE + 5, 1000) }
        assertThrows(IllegalArgumentException::class.java) { TimeBuckets.fixed(Long.MAX_VALUE - 5, Long.MAX_VALUE, 1000) }
        assertThrows(IllegalArgumentException::class.java) { TimeBuckets.days(0, 40_000 * TimeBuckets.DAY, ZoneId.of("UTC")) }
        assertThrows(IllegalArgumentException::class.java) {
            TimeBuckets.days(Long.MAX_VALUE - 5, Long.MAX_VALUE, ZoneId.of("UTC"))
        }
    }

    @Test
    fun `没有桶时求和是空的，时间在桶外的不计入`() {
        assertArrayEquals(LongArray(0), TimeBuckets.sum(emptyList(), listOf(1L to 5L), { it.first }, { it.second }))
        val buckets = TimeBuckets.fixed(0, 20, 10)
        assertArrayEquals(
            longArrayOf(3, 4),
            TimeBuckets.sum(buckets, listOf(-1L to 100L, 0L to 1L, 9L to 2L, 10L to 4L, 20L to 100L), { it.first }, { it.second }),
        )
        assertEquals(-1, TimeBuckets.indexOf(buckets, 20))
        assertEquals(1, TimeBuckets.indexOf(buckets, 19))
    }
}
